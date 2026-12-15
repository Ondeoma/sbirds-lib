package sbirds.http

import cats.effect.*
import org.http4s.*
import org.typelevel.ci.CIString

/**
 * すべての応答に付けるセキュリティのヘッダー.
 * 既定（Policy()）は、nosniff・X-Frame-Options: DENY・Referrer-Policy: strict-origin-when-cross-origin を付け、
 * 応答が自分で CSP を付けていなければ、何も読み込ませない CSP（StrictCsp. frame-ancestors 'none' を含む）を付ける
 * （API・エラーの画面向け. 画面の配信は画面に合わせた CSP を自分で付ける）. HSTS は hsts に値を渡したときだけ.
 * {{{
 * SecurityHeaders.app(SecurityHeaders.Policy(hsts = SecurityHeaders.hsts(cfg.cookieSecure)))(httpApp)
 * }}}
 */
object SecurityHeaders {

  val StrictCsp =
    "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"

  /** 画面を iframe に入れさせないだけの CSP（画面の配信に CSP を付けていないサービス向け）. */
  val FrameCsp = "frame-ancestors 'none'; base-uri 'self'; object-src 'none'"

  val HstsOneYear = "max-age=31536000"

  /** https で公開しているときだけ HSTS を付ける. */
  def hsts(https: Boolean, value: String = HstsOneYear): Option[String] = Option.when(https)(value)

  /**
   * 付けるヘッダー（None は付けない）.
   * 応答（ルート）が自分で付けたヘッダー（より厳しい CSP・X-Frame-Options など）は上書きせずに残す. HTML 以外の応答にも付ける.
   * extra: そのほかのヘッダー（Permissions-Policy など）.
   */
  final case class Policy(hsts: Option[String] = None,
                          frameOptions: Option[String] = Some("DENY"),
                          referrer: Option[String] = Some("strict-origin-when-cross-origin"),
                          csp: Option[String] = Some(StrictCsp),
                          extra: List[(String, String)] = Nil)

  def apply(policy: Policy)(routes: HttpRoutes[IO]): HttpRoutes[IO] = routes.map(add(_, policy))

  /** アプリ全体（見つからない 404・内部エラーの 500 を含む）に付ける. */
  def app(policy: Policy)(app: HttpApp[IO]): HttpApp[IO] = app.map(add(_, policy))

  /** 要求ごとに付けるものを変える（埋め込み用のページだけ frame-ancestors を緩める、など）. */
  def routesWith(policy: Request[IO] => Policy)(routes: HttpRoutes[IO]): HttpRoutes[IO] =
    HttpRoutes[IO](req => routes.run(req).map(add(_, policy(req))))

  def appWith(policy: Request[IO] => Policy)(app: HttpApp[IO]): HttpApp[IO] =
    HttpApp[IO](req => app.run(req).map(add(_, policy(req))))

  /**
   * IdP（OIDC_ISSUER. sruru）のオリジン. 画面が sruru に、このブラウザのアカウントを問い合わせる（sbirds.web.Sso）ので、
   * 画面の CSP の connect-src に足す.
   */
  lazy val ssoOrigin: Option[String] =
    sys.env.get("OIDC_ISSUER").flatMap(Spa.origin)

  /** 1つの応答に付ける. */
  def add(r: Response[IO], p: Policy): Response[IO] = {
    def has(name: String): Boolean = r.headers.get(CIString(name)).isDefined
    val all = List(
      Some("X-Content-Type-Options" -> "nosniff"),
      p.frameOptions.map("X-Frame-Options" -> _),
      p.referrer.map("Referrer-Policy" -> _),
      p.hsts.map("Strict-Transport-Security" -> _),
      p.csp.map("Content-Security-Policy" -> _)
    ).flatten ++ p.extra
    r.putHeaders(all.filterNot((k, _) => has(k)).map(h => Header.ToRaw.keyValuesToRaw(h))*)
  }

  /**
   * 先頭のパスの区切りが prefix（既定は api. /api/…）の応答に Cache-Control: no-store を付ける
   * （トークン・シークレットの値などを返す API を、ブラウザ・中継のキャッシュに残さない）.
   */
  def noStore(app: HttpRoutes[IO], prefix: String = "api"): HttpRoutes[IO] = cats.data.Kleisli { req =>
    val hit = req.pathInfo.segments.headOption.exists(_.decoded() == prefix)
    if hit then app(req).map(_.putHeaders(org.http4s.headers.`Cache-Control`(CacheDirective.`no-store`)))
    else app(req)
  }
}
