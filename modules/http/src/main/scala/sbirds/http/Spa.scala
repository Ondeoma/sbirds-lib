package sbirds.http

import cats.effect.*
import cats.syntax.all.*
import fs2.io.file.Path
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.server.staticcontent.*
import sbirds.auth.AppNames

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/** ビルド済みの画面（Vite の dist）の配信. 存在しないパスは index.html を返す（SPA）. */
object Spa {

  /** バックエンドのパスか（画面の index.html を返さない）: パスが "/" + 名前 で始まる（"api" は /api・/api/x・/apix に当たる）. */
  def startsWith(names: String*): Request[IO] => Boolean =
    req => names.exists(n => req.pathInfo.renderString.startsWith("/" + n))

  /** バックエンドのパスか: パスの最初の区切りが名前と同じ（"api" は /api・/api/x に当たり、/apix には当たらない）. */
  def firstSegment(names: String*): Request[IO] => Boolean = {
    val set = names.toSet
    req => set.contains(req.pathInfo.segments.headOption.map(_.decoded()).getOrElse(""))
  }

  /**
   * dir のファイルを返し、無ければ（backend に当たらない GET なら）index.html を返す.
   * Cache-Control は /assets/（ファイル名に内容のハッシュが入る）なら長期、人によって中身が変わるもの（表示名を入れた
   * index.html・manifest）は private, no-cache、それ以外は no-cache.
   * notFound: index.html が無いときの応答（既定は空の 404）.
   * LoggerFactory は各サービスの Main の given（Slf4jFactory）をそのまま使う.
   * finish: 応答の仕上げ（画面の CSP を付ける、特定のファイルだけ Cache-Control を変える、など. Cache-Control を付けた後に呼ぶ）.
   * appNames: ログイン中の人に見せるアプリの表示名（各サービスの SessionAuth.appNames）. 渡すと、index.html の <title> と
   * タブのアイコン・PWA の manifest の名前を、sruru に登録したものにする（[[indexPage]]・[[manifest]]）.
   */
  def routes(dir: String,
             backend: Request[IO] => Boolean,
             notFound: IO[Response[IO]] = NotFound(),
             finish: (Request[IO], Response[IO]) => Response[IO] = (_, r) => r,
             appNames: Request[IO] => IO[Map[String, String]] = _ => IO.pure(Map.empty))(using
    org.typelevel.log4cats.LoggerFactory[IO]): HttpRoutes[IO] = {
    val page = indexPage(dir, appNames, notFound)
    // / と /index.html はファイルの配信より先に受ける（そのままだとファイルの配信が index.html を返すため）
    val direct = HttpRoutes.of[IO] {
      case req @ GET -> Root => page(req)
      case req @ GET -> Root / "index.html" => page(req)
    }
    val files = direct <+> manifest(dir, appNames) <+> fileService[IO](FileService.Config(dir))
    val index = HttpRoutes.of[IO] { case req @ GET -> _ if !backend(req) => page(req) }
    HttpRoutes[IO] { req =>
      val path = req.pathInfo.renderString
      (files <+> index).run(req).map { r =>
        val cc =
          if path.startsWith("/assets/") then "public, max-age=31536000, immutable"
          else if path == ManifestPath || personal(r) then "private, no-cache"
          else "no-cache"
        finish(req, r.putHeaders("Cache-Control" -> cc))
      }
    }
  }

  /** 人によって中身が変わる応答か（Vary: Cookie を付けたもの）. */
  private def personal(r: Response[IO]): Boolean =
    r.headers.get(org.typelevel.ci.CIString("Vary")).exists(_.exists(_.value.equalsIgnoreCase("Cookie")))

  /** ログイン中の人に見せる、このサービス自身の表示名とロゴの URL（無い・取れないときは None）. */
  private final case class Self(name: Option[String], logo: Option[String])

  private def selfOf(appNames: Request[IO] => IO[Map[String, String]], req: Request[IO]): IO[Self] =
    appNames(req).handleError(_ => Map.empty).map { m =>
      def get(k: String) = m.get(k).map(_.trim).filter(_.nonEmpty)
      Self(get(AppNames.SelfKey), get(AppNames.LogoPrefix + AppNames.SelfKey).filter(safeUrl))
    }

  /** アイコンに使える URL か（http・https、またはこのサーバーのパス. javascript: などは使わない）. */
  private def safeUrl(u: String): Boolean =
    u.startsWith("https://") || u.startsWith("http://") || (u.startsWith("/") && !u.startsWith("//"))

  private def readFile(dir: String, name: String): IO[Option[String]] =
    IO.blocking(java.nio.file.Files.readString(java.nio.file.Path.of(dir, name))).attempt.map(_.toOption)

  /**
   * 画面の index.html. 表示名があれば <title> をその名前に、ロゴ（sruru のアプリケーションのアイコン）があればタブのアイコン
   * （<link rel="icon">）をそのロゴにして返す（ブックマークやタブに、読み込んだ直後から表示名とロゴが出るように）.
   * 人によって中身が変わるので、共有のキャッシュには置かせず（private・Vary: Cookie）、ETag も付けない.
   * 表示名もロゴも無ければ、ファイルをそのまま返す.
   */
  def indexPage(dir: String, appNames: Request[IO] => IO[Map[String, String]], notFound: IO[Response[IO]])(using
    org.typelevel.log4cats.LoggerFactory[IO]): Request[IO] => IO[Response[IO]] =
    req =>
      selfOf(appNames, req).flatMap {
        case Self(None, None) => StaticFile.fromPath(Path(dir) / "index.html", Some(req)).getOrElseF(notFound)
        case Self(name, logo) =>
          readFile(dir, "index.html").flatMap {
            case Some(html) =>
              val out = logo.foldLeft(name.foldLeft(html)(retitle))(relink)
              IO.pure(Response[IO](Status.Ok)
                .withEntity(out)
                .withContentType(headers.`Content-Type`(MediaType.text.html, Charset.`UTF-8`))
                .putHeaders("Vary" -> "Cookie"))
            case None => notFound
          }
      }

  private val TitleTag = "(?is)<title>.*?</title>".r

  /** HTML の最初の <title> の中身を name にする（HTML のエスケープをする）. <title> が無ければそのまま. */
  def retitle(html: String, name: String): String =
    TitleTag.replaceFirstIn(
      html,
      scala.util.matching.Regex.quoteReplacement(s"<title>${sbirds.shared.Html.escape(name)}</title>")
    )

  private val IconLink = """(?is)<link\b[^>]*\brel\s*=\s*["']?(?:shortcut\s+)?icon(?=["'\s/>])[^>]*>\s*""".r

  /**
   * HTML のタブのアイコン（<link rel="icon">. 複数あってもすべて）を、url の 1 つにする（最初のものの場所に置く）.
   * 形式（SVG・PNG など）は url の先に任せるので、type・sizes は付けない. アイコンの link が無ければそのまま.
   */
  def relink(html: String, url: String): String =
    IconLink.findFirstMatchIn(html).fold(html) { m =>
      val tag = s"""<link rel="icon" href="${sbirds.shared.Html.escape(url)}"/>"""
      html.substring(0, m.start) + tag + "\n" + IconLink.replaceAllIn(html.substring(m.start), "")
    }

  /** PWA の manifest のパス（frontend/public/manifest.webmanifest） */
  val ManifestPath = "/manifest.webmanifest"

  /**
   * PWA の manifest（dir/manifest.webmanifest）の name・short_name を、ログイン中の人に見せる表示名（sruru に登録したアプリの名前.
   * グループごとの上書きを反映済み）に差し替えて返す. 表示名が無い（ログインしていない・sruru が名前を入れていない）ときは
   * 何も返さず、ファイルをそのまま返す配信に任せる.
   * ブラウザが Cookie を付けて manifest を取りに来るよう、index.html の link に crossorigin="use-credentials" を付ける.
   * 人によって中身が変わるので、共有のキャッシュには置かせない（private・Vary: Cookie）.
   */
  def manifest(dir: String, appNames: Request[IO] => IO[Map[String, String]]): HttpRoutes[IO] =
    HttpRoutes[IO] {
      case req @ GET -> _ if req.pathInfo.renderString == ManifestPath =>
        cats.data.OptionT(selfOf(appNames, req).map(_.name).flatMap {
          case None => IO.pure(None)
          case Some(name) =>
            readFile(dir, ManifestPath.drop(1)).map {
              _.flatMap(renameManifest(_, name)).map { body =>
                Response[IO](Status.Ok)
                  .withEntity(body)
                  .withContentType(headers.`Content-Type`(
                    new MediaType("application", "manifest+json"),
                    Charset.`UTF-8`
                  ))
                  .putHeaders("Vary" -> "Cookie")
              }
            }
        })
      case _ => cats.data.OptionT.none
    }

  /** manifest（JSON）の name・short_name を name にする. JSON として読めなければ None. */
  def renameManifest(json: String, name: String): Option[String] =
    io.circe.jawn.parse(json).toOption.flatMap(_.asObject).map { o =>
      io.circe.Json.fromJsonObject(o.add(
        "name",
        io.circe.Json.fromString(name)
      ).add("short_name", io.circe.Json.fromString(name))).spaces2
    }

  /** 画面の index.html の中身（CSP に載せるハッシュを計算するために、起動のときに読む）. */
  def indexHtml(dir: String): IO[String] =
    IO.blocking(java.nio.file.Files.readString(java.nio.file.Path.of(dir, "index.html")))

  /** index.html に直接書いたスクリプト（`<script>…</script>`）を CSP の script-src で許すための値（'sha256-…'）. */
  def inlineScriptHashes(indexHtml: String): List[String] =
    "(?s)<script>(.*?)</script>".r.findAllMatchIn(indexHtml).map { m =>
      val d = MessageDigest.getInstance("SHA-256").digest(m.group(1).getBytes(StandardCharsets.UTF_8))
      s"'sha256-${Base64.getEncoder.encodeToString(d)}'"
    }.toList

  /**
   * 画面（index.html）の CSP. スクリプトは自分のサイトのものと、index.html に直接書いたもの（ハッシュで許す）と rum だけ.
   * rum は skorimako のブラウザの観測（RUM）のオリジン（`RumRoutes.origin`. 読み込みと送信を許す）.
   * 送信は自分のサイト・rum・IdP（`SecurityHeaders.ssoOrigin`）に限る.
   *
   * @param idp            img-src に足すオリジン（ヘッダーのロゴ・アイコンを出す IdP. `origin`・`httpOrigin` で作る）
   * @param img            img-src の既定の値（回答の画面など外の画像を読ませないときは "'self' data: blob:"）
   * @param afterImg       img-src の後ろに足すディレクティブ（"font-src 'self' data:" など）
   * @param frameAncestors frame-ancestors の値（どのサイトの iframe にも入れる埋め込みの画面は "*"）
   * @param formActionLast form-action を frame-ancestors の後ろに置く（並びはサービスの今の値に合わせる. 意味は変わらない）
   */
  def pageCsp(indexHtml: String,
              rum: Option[String],
              idp: Option[String] = None,
              img: String = "'self' data: blob: https:",
              afterImg: List[String] = Nil,
              frameAncestors: String = "'none'",
              formActionLast: Boolean = true): String = {
    val frame = s"frame-ancestors $frameAncestors"
    val form = "form-action 'self'"
    (List(
      "default-src 'self'",
      ("script-src 'self'" :: inlineScriptHashes(indexHtml) ++ rum.toList).mkString(" "),
      "style-src 'self' 'unsafe-inline'",
      (s"img-src $img" :: idp.toList).mkString(" ")
    ) ++ afterImg ++ List(
      ("connect-src 'self'" :: rum.toList ++ SecurityHeaders.ssoOrigin.toList).mkString(" "),
      "object-src 'none'",
      "base-uri 'self'"
    ) ++ (if formActionLast then List(frame, form) else List(form, frame))).mkString("; ")
  }

  /**
   * スクリプトだけを縛る画面の CSP（default-src を持たない. 別のサイトの iframe・通信・プレビューを縛らずに、
   * スクリプトの読み込み元だけを絞るときに使う）. base（frame-ancestors・base-uri など）の後ろに
   * script-src（自分のサイト・index.html に直接書いたもの〈ハッシュ〉・scripts・rum の順）を付ける.
   *
   * @param base    script-src の前に置くディレクティブ（"frame-ancestors 'self'; base-uri 'self'" のように ; で区切ってもよい）
   * @param scripts script-src に足すオリジン（埋め込む別のサーバーの api.js など）
   * @param rum     skorimako のブラウザの観測（RUM）のオリジン（`RumRoutes.origin`）
   */
  def scriptOnlyCsp(indexHtml: String, base: String, scripts: List[String] = Nil, rum: Option[String] = None): String =
    s"$base; ${("script-src 'self'" :: inlineScriptHashes(indexHtml) ++ scripts ++ rum.toList).mkString(" ")}"

  /** URL のオリジン（scheme://host:port. 読めなければ None）. */
  def origin(url: String): Option[String] =
    scala.util.Try(java.net.URI.create(url)).toOption
      .filter(u => u.getScheme != null && u.getAuthority != null).map(u => s"${u.getScheme}://${u.getAuthority}")

  /**
   * IdP が http（開発環境など）のときだけ、そのオリジン（https の画像は img-src の https: でもとから許している）.
   * issuer は OIDC_ISSUER の値.
   */
  def httpOrigin(issuer: Option[String]): Option[String] =
    issuer.flatMap(u => scala.util.Try(java.net.URI.create(u)).toOption)
      .filter(u => u.getScheme == "http" && u.getAuthority != null).map(u => s"http://${u.getAuthority}")
}
