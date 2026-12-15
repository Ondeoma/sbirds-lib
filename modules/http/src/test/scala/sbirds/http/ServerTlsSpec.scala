package sbirds.http

import cats.effect.*
import com.comcast.ip4s.*
import munit.CatsEffectSuite
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.ember.server.EmberServerBuilder
import sbirds.http.ServerTls.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.security.KeyStore
import java.util.Base64
import javax.net.ssl.{SSLContext, TrustManagerFactory}

/** 環境変数に証明書と鍵があれば TLS で待ち受けること（自己署名の証明書で、実際に https で応答を取る）. */
class ServerTlsSpec extends CatsEffectSuite {

  private given org.typelevel.log4cats.LoggerFactory[IO] = org.typelevel.log4cats.noop.NoOpFactory[IO]

  private val app: HttpApp[IO] = HttpRoutes.of[IO] { case GET -> Root / "healthz" => Ok("ok") }.orNotFound

  /** keytool で自己署名の証明書（127.0.0.1・localhost）を作り、PEM の証明書と鍵（PKCS#8）のファイルに書き出す. */
  private val pem = ResourceSuiteLocalFixture(
    "pem",
    Resource.make(IO.blocking {
      val dir = Files.createTempDirectory("server-tls")
      val p12 = dir.resolve("self.p12")
      val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString
      val p = new ProcessBuilder(
        keytool,
        "-genkeypair",
        "-alias",
        "tls",
        "-keyalg",
        "EC",
        "-groupname",
        "secp256r1",
        "-dname",
        "CN=localhost",
        "-validity",
        "2",
        "-keystore",
        p12.toString,
        "-storetype",
        "PKCS12",
        "-storepass",
        "changeit",
        "-ext",
        "SAN=dns:localhost,ip:127.0.0.1"
      ).redirectErrorStream(true).start()
      val out = new String(p.getInputStream.readAllBytes())
      assert(p.waitFor() == 0, out)
      val ks = KeyStore.getInstance("PKCS12")
      val in = Files.newInputStream(p12)
      try ks.load(in, "changeit".toCharArray)
      finally in.close()
      def block(kind: String, der: Array[Byte]) =
        s"-----BEGIN $kind-----\n${Base64.getMimeEncoder.encodeToString(der)}\n-----END $kind-----\n"
      Files.writeString(dir.resolve("tls.crt"), block("CERTIFICATE", ks.getCertificate("tls").getEncoded))
      Files.writeString(
        dir.resolve("tls.key"),
        block("PRIVATE KEY", ks.getKey("tls", "changeit".toCharArray).getEncoded)
      )
      (dir, ks)
    })((dir, _) => IO.blocking(Files.list(dir).forEach(Files.delete(_))) *> IO.blocking(Files.delete(dir)))
  )

  override def munitFixtures = List(pem)

  private def env(vars: (String, String)*): Env = new Env(vars.toMap.get)

  private def tlsEnv(extra: (String, String)*): Env = {
    val dir = pem()._1
    env((List(
      "HTTP_TLS_CERT_FILE" -> dir.resolve("tls.crt").toString,
      "HTTP_TLS_KEY_FILE" -> dir.resolve("tls.key").toString
    ) ++
      extra)*)
  }

  /** 自己署名の証明書だけを信じるクライアント. */
  private def client: HttpClient = {
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm)
    val trust = KeyStore.getInstance("PKCS12")
    trust.load(null, null)
    trust.setCertificateEntry("self", pem()._2.getCertificate("tls"))
    tmf.init(trust)
    val ctx = SSLContext.getInstance("TLS")
    ctx.init(null, tmf.getTrustManagers, null)
    HttpClient.newBuilder().version(
      HttpClient.Version.HTTP_1_1
    ).sslContext(ctx).connectTimeout(java.time.Duration.ofSeconds(5)).build()
  }

  private def get(url: String): IO[HttpResponse[String]] =
    IO.blocking(client.send(
      HttpRequest.newBuilder(URI.create(url)).timeout(java.time.Duration.ofSeconds(5)).GET().build(),
      HttpResponse.BodyHandlers.ofString()
    ))

  private def freePort: IO[Int] = IO.blocking {
    val s = new java.net.ServerSocket(0)
    try s.getLocalPort
    finally s.close()
  }

  private def builder(port: Int) =
    EmberServerBuilder.default[IO].withHost(ipv4"127.0.0.1").withPort(Port.fromInt(port).get).withHttpApp(app)
      // クライアントが接続を持ったままでも、止めるのを待たない
      .withShutdownTimeout(scala.concurrent.duration.Duration.Zero)

  test("設定: 証明書と鍵が無ければ平文、片方だけ・同じアドレスは誤り") {
    assertEquals(settings(env()), Right(None))
    assert(settings(env("HTTP_TLS_CERT_FILE" -> "/x.crt")).isLeft)
    assert(settings(env("HTTP_TLS_KEY_FILE" -> "/x.key")).isLeft)
    assert(settings(env(
      "HTTP_TLS_CERT_FILE" -> "/x.crt",
      "HTTP_TLS_KEY_FILE" -> "/x.key",
      "HTTP_TLS_HOST" -> "not a host!"
    )).isLeft)
    assert(settings(env(
      "HTTP_TLS_CERT_FILE" -> "/x.crt",
      "HTTP_TLS_KEY_FILE" -> "/x.key",
      "HTTP_TLS_HOST" -> "127.0.0.1",
      "HTTP_PLAIN_HOST" -> "127.0.0.1"
    )).isLeft)
    assertEquals(
      settings(env(
        "HTTP_TLS_CERT_FILE" -> "/x.crt",
        "HTTP_TLS_KEY_FILE" -> "/x.key",
        "HTTP_PLAIN_HOST" -> "127.0.0.1"
      )),
      Right(Some(Settings(Path.of("/x.crt"), Path.of("/x.key"), None, Some(ipv4"127.0.0.1"))))
    )
  }

  test("証明書と鍵があれば https で応答し、平文の要求には応えない") {
    freePort.flatMap { port =>
      builder(port).buildWithTls(tlsEnv()).use { server =>
        for {
          r <- get(s"https://127.0.0.1:${server.address.port.value}/healthz")
          plain <- get(s"http://127.0.0.1:$port/healthz").attempt
        } yield {
          assertEquals(r.statusCode, 200)
          assertEquals(r.body, "ok")
          assert(server.isSecure)
          assert(plain.fold(_ => true, _.statusCode != 200), "平文で応答した")
        }
      }
    }
  }

  test("HTTP_PLAIN_HOST があれば、同じポートのそのアドレスでは平文でも応答する") {
    // TLS は 127.0.0.1、平文は ::1（同じ機械の中のヘルスチェックの代わり）
    freePort.flatMap { port =>
      builder(port).buildWithTls(tlsEnv("HTTP_TLS_HOST" -> "127.0.0.1", "HTTP_PLAIN_HOST" -> "::1")).use { _ =>
        for {
          tls <- get(s"https://127.0.0.1:$port/healthz")
          plain <- get(s"http://[::1]:$port/healthz")
        } yield {
          assertEquals(tls.statusCode, 200)
          assertEquals(plain.statusCode, 200)
        }
      }
    }
  }

  test("設定が無ければ build と同じ（平文）") {
    freePort.flatMap { port =>
      builder(port).buildWithTls(env()).use { server =>
        get(s"http://127.0.0.1:${server.address.port.value}/healthz").map(r => assertEquals(r.statusCode, 200))
      }
    }
  }

  test("鍵が読めなければ起動しない（SBL-9801）") {
    val dir = pem()._1
    val bad = env(
      "HTTP_TLS_CERT_FILE" -> dir.resolve("tls.crt").toString,
      "HTTP_TLS_KEY_FILE" -> dir.resolve("tls.crt").toString
    )
    builder(0).buildWithTls(bad).use_.attempt.map {
      case Left(e: sbirds.shared.AppError) => assertEquals(e.code.code, "SBL-9801")
      case other => fail(s"起動してしまった: $other")
    }
  }
}
