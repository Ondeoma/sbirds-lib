package sbirds.observe

import cats.effect.*
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender
import io.opentelemetry.instrumentation.runtimetelemetry.RuntimeTelemetry
import org.typelevel.otel4s.Attribute
import org.typelevel.otel4s.baggage.BaggageManager
import org.typelevel.otel4s.context.LocalProvider
import org.typelevel.otel4s.instrumentation.ce.IORuntimeMetrics
import org.typelevel.otel4s.metrics.{Meter, MeterProvider}
import org.typelevel.otel4s.oteljava.OtelJava
import org.typelevel.otel4s.oteljava.context.{Context, IOLocalContextStorage}
import org.typelevel.otel4s.trace.Tracer

import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*

/** 操作したユーザー（ログ・トレース・メトリクスに載せる）. */
final case class Actor(id: String, name: String)

/**
 * OpenTelemetry（otel4s-oteljava）. ログ・メトリクス・トレースを OTLP で skorimako などに送る.
 *
 * 送り先は OpenTelemetry の標準の環境変数で決める（`OTEL_EXPORTER_OTLP_ENDPOINT`・`OTEL_EXPORTER_OTLP_HEADERS` など）.
 * `OTEL_EXPORTER_OTLP_ENDPOINT` がなければ何も送らない（ログは標準出力だけ）.
 *
 * リソースには service.version（引数）・service.namespace（sbirds）・deployment.environment.name（`DEPLOY_ENV`. Telemetry.environment）を付ける.
 * `OTEL_RESOURCE_ATTRIBUTES` に同じキーがあればそちらが優先.
 *
 * トレースの文脈は IOLocal に持ち（IOLocalContextStorage）、Java のライブラリ（logback）からも同じ文脈が見える.
 * そのため、ログにトレースの ID・操作したユーザーが付く.
 */
final class Telemetry private[observe] (val tracer: Tracer[IO],
                                        val meter: Meter[IO],
                                        val baggage: BaggageManager[IO],
                                        val enabled: Boolean)

object Telemetry {

  @volatile private var cur: Telemetry =
    new Telemetry(Tracer.noop[IO], Meter.noop[IO], BaggageManager.noop[IO], false)

  /** 起動時に作ったもの（作る前は何もしない）. */
  def current: Telemetry = cur

  /** 要求ごとの「操作したユーザー」を入れる箱（HTTP のミドルウェアが作り、authed が入れ、アクセスログが読む）. */
  private[observe] val actorSlot: IOLocal[Option[AtomicReference[Option[Actor]]]] =
    IOLocal[Option[AtomicReference[Option[Actor]]]](None).syncStep(100)
      .flatMap(_.leftMap(_ => new Error("IOLocal の初期化に失敗しました")).liftTo[SyncIO]).unsafeRunSync()

  /**
   * IOApp の main の最初に呼ぶ. IOLocal の文脈を Java のライブラリ（logback）からも見えるようにする.
   * （`-Dcats.effect.trackFiberContext=true` と同じ. 起動スクリプトに書かなくてよいよう、ここで設定する）
   */
  def prepare(): Unit = System.setProperty("cats.effect.trackFiberContext", "true")

  /**
   * 環境（リソースの deployment.environment.name）. `DEPLOY_ENV`（例: production・staging・development）、
   * なければ `DEV_LOGIN=true` のとき development、どちらでもなければ None（送らない）.
   */
  def environment(env: Map[String, String]): Option[String] = {
    def opt(k: String) = env.get(k).map(_.trim).filter(_.nonEmpty)
    opt("DEPLOY_ENV").orElse(opt("DEV_LOGIN").filter(_.equalsIgnoreCase("true")).map(_ => "development"))
  }

  /** リソースに付ける属性（OTEL_RESOURCE_ATTRIBUTES で上書きできる）. version が空なら dev. */
  def resourceAttributes(version: String, env: Map[String, String]): Map[String, String] =
    Map(
      "service.version" -> Option(version).map(_.trim).filter(_.nonEmpty).getOrElse("dev"),
      "service.namespace" -> "sbirds"
    ) ++ environment(env).map("deployment.environment.name" -> _)

  /**
   * 起動する. service はサービスの名前（`OTEL_SERVICE_NAME` があればそちら）、version はリソースの service.version.
   * 送り先がないときも作る（ログのユーザー・トレースの ID の仕組みは同じに動き、送らないだけ）.
   */
  def resource(service: String, version: String, runtime: IORuntime): Resource[IO, Telemetry] = {
    given LocalProvider[IO, Context] = IOLocalContextStorage.localProvider[IO]
    val env = sys.env
    val enabled = env.get("OTEL_EXPORTER_OTLP_ENDPOINT").exists(_.trim.nonEmpty) &&
      !env.get("OTEL_SDK_DISABLED").exists(_.equalsIgnoreCase("true"))
    // 環境変数（OTEL_*）が優先. ここはその既定値
    val defaults = Map(
      "otel.sdk.disabled" -> (!enabled).toString,
      "otel.service.name" -> service,
      "otel.exporter.otlp.protocol" -> "http/protobuf",
      "otel.traces.exporter" -> "otlp",
      "otel.metrics.exporter" -> "otlp",
      "otel.logs.exporter" -> "otlp",
      "otel.metric.export.interval" -> "30000",
      "otel.traces.sampler" -> "parentbased_traceidratio",
      "otel.traces.sampler.arg" -> "1.0",
      // baggage（操作したユーザーの ID・名前）は外向きの要求に載せない（Webhook やプッシュの送り先に漏れる）
      "otel.propagators" -> "tracecontext"
    )
    // リソースの属性は既定値として先に置き、自動設定のリソース（OTEL_RESOURCE_ATTRIBUTES・OTEL_SERVICE_NAME を含む）で上書きする
    val attrs = resourceAttributes(version, env)
    for {
      otel <- OtelJava.autoConfigured[IO](
        _.addPropertiesSupplier(() => defaults.asJava)
          .addResourceCustomizer { (res, _) =>
            val b = io.opentelemetry.api.common.Attributes.builder()
            attrs.foreach((k, v) => b.put(k, v))
            io.opentelemetry.sdk.resources.Resource.create(b.build()).merge(res)
          }
      )
      _ <- Resource.eval(IO(OpenTelemetryAppender.install(otel.underlying)))
      _ <- Resource.fromAutoCloseable(IO(RuntimeTelemetry.create(otel.underlying)))
      _ <- {
        given MeterProvider[IO] = otel.meterProvider
        IORuntimeMetrics.register[IO](runtime.metrics, IORuntimeMetrics.Config.default)
      }
      tracer <- Resource.eval(otel.tracerProvider.tracer(service).withVersion(version).get)
      meter <- Resource.eval(otel.meterProvider.meter(service).withVersion(version).get)
      t = new Telemetry(tracer, meter, otel.baggageManager, enabled)
      _ <- Resource.make(IO { cur = t })(_ =>
        IO { cur = new Telemetry(Tracer.noop[IO], Meter.noop[IO], BaggageManager.noop[IO], false) }
      )
      _ <- Resource.eval(Metrics.init(meter))
      _ <- Resource.eval(DbTelemetry.init)
      _ <- Resource.eval(IO(org.slf4j.LoggerFactory.getLogger("telemetry").info(
        if enabled then
          s"OpenTelemetry: ${env.getOrElse("OTEL_EXPORTER_OTLP_ENDPOINT", "")} へ送ります（service.name=${env.getOrElse("OTEL_SERVICE_NAME", service)}・" +
            s"service.version=${attrs("service.version")}・deployment.environment.name=${attrs.getOrElse("deployment.environment.name", "なし")}）"
        else "OpenTelemetry: OTEL_EXPORTER_OTLP_ENDPOINT が未設定のため送りません"
      )))
    } yield t
  }

  /**
   * 操作したユーザーを、いまのスパンの属性（user.id・user.name）と、この中で出すログ（MDC の baggage.user.id・baggage.user.name）に載せる.
   * 各サービスの authed（ログインの確認）で、処理の本体をこれで囲む.
   */
  def withUser[A](id: String, name: String)(fa: IO[A]): IO[A] = {
    val t = cur
    actorSlot.get.flatMap(_.traverse_(r => IO(r.set(Some(Actor(id, name)))))) *>
      t.tracer.currentSpanOrNoop.flatMap(_.addAttributes(List(
        Attribute("user.id", id),
        Attribute("user.name", name)
      ))) *>
      t.baggage.local(_.updated("user.id", id).updated("user.name", name))(fa)
  }

  /**
   * 処理をスパンで囲む（トレースの内訳に出る）. いまのスパンがあればその子、なければ新しいトレース（裏の処理の1件など）.
   * 例: `Telemetry.span("task.create", "task.id" -> id.toString)(io)`
   */
  def span[A](name: String, kv: (String, String)*)(fa: IO[A]): IO[A] =
    cur.tracer.spanBuilder(name).addAttributes(kv.map((k, v) => Attribute(k, v))).build.use { s =>
      fa.onError(e =>
        s.recordException(e) *> s.setStatus(org.typelevel.otel4s.trace.StatusCode.Error, e.getClass.getSimpleName)
      )
    }

  /** いまのスパンに利用者を付ける（withUser で包めないところ向け）. */
  def tagUser(id: String, name: String): IO[Unit] =
    cur.tracer.currentSpanOrNoop.flatMap(_.addAttributes(List(Attribute("user.id", id), Attribute("user.name", name))))

  /**
   * スレッドで動く同期の処理（SMTP・IMAP・POP3 のセッションなど）のためのスパン. Resource を開いている間がスパンの長さ.
   * within で包んだ IO（DB など）は、このスパンの子になる.
   */
  def open(name: String, kv: (String, String)*): Resource[IO, OpenSpan] =
    cur.tracer.spanBuilder(name).addAttributes(kv.map((k, v) => Attribute(k, v))).build.resource.map(new OpenSpan(_))
}

/** Telemetry.open で開いたスパン. */
final class OpenSpan private[observe] (res: org.typelevel.otel4s.trace.SpanOps.Res[IO]) {
  private def span = res.span

  /** io をこのスパンの子として動かす. */
  def within[A](io: IO[A]): IO[A] = res.trace(io)

  def addAttributes(kv: (String, String)*): IO[Unit] = span.addAttributes(kv.map((k, v) => Attribute(k, v)))

  def fail(e: Throwable): IO[Unit] =
    span.recordException(e) *> span.setStatus(org.typelevel.otel4s.trace.StatusCode.Error, e.getClass.getSimpleName)
}
