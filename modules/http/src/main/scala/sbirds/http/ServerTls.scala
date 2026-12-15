package sbirds.http

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.Host
import fs2.io.net.Network
import fs2.io.net.tls.TLSParameters
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.server.Server
import sbirds.observe.Log
import sbirds.shared.{AppError, LibErrorCode}

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.cert.{CertificateFactory, X509Certificate}
import java.security.spec.PKCS8EncodedKeySpec
import java.security.{KeyFactory, KeyStore, PrivateKey}
import java.util.Base64
import javax.net.ssl.{KeyManagerFactory, SSLContext}

/**
 * HTTP のサーバーを、環境変数に証明書と鍵があれば TLS で待ち受ける（入口〈traefik〉→ アプリ・ノードどうしの通信を守る）.
 * {{{
 * import sbirds.http.ServerTls.buildWithTls
 * EmberServerBuilder.default[IO].withHost(cfg.bindHost).withPort(...).withHttpApp(app).buildWithTls   // .build の代わり
 * }}}
 * 環境変数:
 *   - HTTP_TLS_CERT_FILE・HTTP_TLS_KEY_FILE: 証明書（PEM. 鎖でもよい）と秘密鍵（PEM の PKCS#8 か PKCS#1 の RSA）のファイル.
 *     両方とも無ければ今までどおり平文（builder の設定のまま）. 片方だけなら設定の誤りとして起動しない.
 *   - HTTP_TLS_HOST: TLS で待ち受けるアドレス（無ければ builder のアドレス〈BIND_HOST〉）.
 *   - HTTP_PLAIN_HOST: TLS のときに、同じポートで平文でも待ち受けるアドレス（127.0.0.1 など. 同じ機械の中の
 *     ヘルスチェック・管理の API 用）. 無ければ平文では待ち受けない. TLS のアドレスと重ならないようにする
 *     （HTTP_TLS_HOST を VM の IP、HTTP_PLAIN_HOST を 127.0.0.1 にする. 0.0.0.0 と 127.0.0.1 は同じポートで重なる）.
 * 証明書は起動のときに読む（入れ替えたら起動し直す）.
 */
object ServerTls {

  final case class Settings(cert: Path, key: Path, host: Option[Host], plainHost: Option[Host])

  /** 環境変数から読む. 証明書と鍵が両方とも無ければ Right(None)（平文）. 誤りは Left（文言）. */
  def settings(env: Env = Env): Either[String, Option[Settings]] = {
    def host(name: String): Either[String, Option[Host]] =
      env.opt(name).traverse(h => Host.fromString(h).toRight(s"$name は IP アドレスかホスト名で書いてください"))
    (env.opt("HTTP_TLS_CERT_FILE"), env.opt("HTTP_TLS_KEY_FILE")) match {
      case (None, None) => Right(None)
      case (Some(c), Some(k)) =>
        for {
          h <- host("HTTP_TLS_HOST")
          p <- host("HTTP_PLAIN_HOST")
          _ <- Either.cond(p.isEmpty || p != h, (), "HTTP_PLAIN_HOST は HTTP_TLS_HOST と違うアドレスにしてください")
        } yield Some(Settings(Path.of(c), Path.of(k), h, p))
      case _ => Left("HTTP_TLS_CERT_FILE と HTTP_TLS_KEY_FILE は両方とも設定してください")
    }
  }

  /** TLS 1.3・1.2 だけ. 暗号は前方秘匿性のある AEAD だけ（JDK が持つものから選ぶ）. */
  def parameters(ctx: SSLContext): TLSParameters = {
    val supported = ctx.getSupportedSSLParameters
    val protocols = List("TLSv1.3", "TLSv1.2").filter(supported.getProtocols.contains)
    val strong = supported.getCipherSuites.toList.filter { c =>
      c.startsWith("TLS_AES_") || c.startsWith("TLS_CHACHA20_") ||
      (c.startsWith("TLS_ECDHE_") && (c.contains("_GCM_") || c.contains("CHACHA20")))
    }
    TLSParameters(protocols = Some(protocols), cipherSuites = Some(strong).filter(_.nonEmpty))
  }

  /** PEM の証明書（鎖）と秘密鍵から、サーバーの SSLContext を作る. 読めなければ IllegalArgumentException. */
  def sslContext(certPem: String, keyPem: String): SSLContext = {
    val cf = CertificateFactory.getInstance("X.509")
    val chain = blocks(certPem, "CERTIFICATE").map(b =>
      cf.generateCertificate(new java.io.ByteArrayInputStream(b)).asInstanceOf[X509Certificate]
    )
    if chain.isEmpty then throw IllegalArgumentException("証明書（BEGIN CERTIFICATE）がありません")
    val key: PrivateKey =
      blocks(keyPem, "PRIVATE KEY").headOption.map(pkcs8)
        .orElse(blocks(keyPem, "RSA PRIVATE KEY").headOption.map(p => pkcs8(wrapPkcs1(p))))
        .getOrElse(throw IllegalArgumentException(
          "秘密鍵は PKCS#8（BEGIN PRIVATE KEY）か PKCS#1（BEGIN RSA PRIVATE KEY）にしてください"
        ))
    val ks = KeyStore.getInstance("PKCS12")
    ks.load(null, null)
    ks.setKeyEntry("tls", key, Array.emptyCharArray, chain.toArray[java.security.cert.Certificate])
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm)
    kmf.init(ks, Array.emptyCharArray)
    val ctx = SSLContext.getInstance("TLS")
    ctx.init(kmf.getKeyManagers, null, null)
    ctx
  }

  /** ファイルから読んで SSLContext を作る. */
  def load(s: Settings): IO[SSLContext] =
    IO.blocking(sslContext(
      Files.readString(s.cert, StandardCharsets.UTF_8),
      Files.readString(s.key, StandardCharsets.UTF_8)
    ))

  extension (b: EmberServerBuilder[IO]) {

    /**
     * build の代わり. HTTP_TLS_CERT_FILE・HTTP_TLS_KEY_FILE があれば TLS で待ち受ける（HTTP_PLAIN_HOST があれば、そこでは平文でも）.
     * 無ければ build と同じ. 設定・証明書の誤りは SBL-9801 をログに出して、起動を止める.
     */
    def buildWithTls: Resource[IO, Server] = buildWithTls(Env)

    def buildWithTls(env: Env): Resource[IO, Server] =
      settings(env) match {
        case Right(None) => b.build
        case Right(Some(s)) =>
          for {
            ctx <- Resource.eval(load(s).handleErrorWith(e => fail(s"${s.cert}・${s.key}: ${e.getMessage}", e)))
            tls = Network[IO].tlsContext.fromSSLContext(ctx)
            server <- s.host.fold(b)(b.withHost).withTLS(tls, parameters(ctx)).build
            _ <- s.plainHost.traverse_(h => b.withHost(h).build)
          } yield server
        case Left(msg) => Resource.eval(fail(msg, null))
      }
  }

  private def fail[A](detail: String, cause: Throwable | Null): IO[A] =
    Log.report(LibErrorCode.ServerTlsInvalid, detail, cause) *>
      IO.raiseError(AppError(LibErrorCode.ServerTlsInvalid, Some(detail), Option(cause)))

  private def blocks(pem: String, kind: String): List[Array[Byte]] =
    s"(?s)-----BEGIN $kind-----(.*?)-----END $kind-----".r.findAllMatchIn(pem).map(m =>
      Base64.getMimeDecoder.decode(m.group(1))
    ).toList

  private def pkcs8(der: Array[Byte]): PrivateKey =
    List("EC", "RSA", "Ed25519").view.flatMap(a =>
      scala.util.Try(KeyFactory.getInstance(a).generatePrivate(new PKCS8EncodedKeySpec(der))).toOption
    ).headOption.getOrElse(throw IllegalArgumentException("秘密鍵を読めません"))

  /** PKCS#1 の RSA 秘密鍵を PKCS#8 に包む. */
  private def wrapPkcs1(pkcs1: Array[Byte]): Array[Byte] = {
    def tag(t: Int, c: Array[Byte]): Array[Byte] = {
      val len = c.length
      val l =
        if len < 128 then Array(len.toByte)
        else { val bs = BigInt(len).toByteArray.dropWhile(_ == 0); Array((0x80 | bs.length).toByte) ++ bs }
      Array(t.toByte) ++ l ++ c
    }
    // AlgorithmIdentifier（rsaEncryption・NULL）
    val algo = java.util.HexFormat.of().parseHex("300d06092a864886f70d0101010500")
    tag(0x30, Array[Byte](0x02, 0x01, 0x00) ++ algo ++ tag(0x04, pkcs1))
  }
}
