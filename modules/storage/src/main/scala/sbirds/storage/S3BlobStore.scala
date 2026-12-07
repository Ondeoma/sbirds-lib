package sbirds.storage

import cats.effect.*
import fs2.Stream
import fs2.io.file.Path
import sbirds.observe.Telemetry
import software.amazon.awssdk.auth.credentials.{AwsBasicCredentials, StaticCredentialsProvider}
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.http.apache.ApacheHttpClient
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.{S3Client, S3Configuration}
import software.amazon.awssdk.services.s3.model.*

import java.net.URI

final case class S3Config(
  endpoint: String,
  region: String,
  bucket: String,
  accessKey: String,
  secretKey: String,
  pathStyle: Boolean = true // 自前の S3 互換ストレージはパス形式が扱いやすい
)

/** S3互換ストレージの実装。AWS SDKの同期クライアントを blocking プールで使う。読み書きはトレースのスパン（s3.put など）にする。 */
final class S3BlobStore private (client: S3Client, bucket: String) extends BlobStore {

  private def span[A](op: String, key: String, kv: (String, String)*)(fa: IO[A]): IO[A] =
    Telemetry.span(s"s3.$op", (List("aws.s3.bucket" -> bucket, "aws.s3.key" -> key) ++ kv)*)(fa)

  def put(key: String, file: Path, contentType: String): IO[Unit] =
    span("put", key, "content_type" -> contentType)(IO.blocking {
      client.putObject(
        PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
        RequestBody.fromFile(file.toNioPath)
      )
    }.void)

  def get(key: String): IO[Option[(BlobMeta, Stream[IO, Byte])]] = get(key, None)

  override def get(key: String, range: Option[(Long, Option[Long])]): IO[Option[(BlobMeta, Stream[IO, Byte])]] = {
    val req = GetObjectRequest.builder().bucket(bucket).key(key)
    range.foreach((from, to) => req.range(s"bytes=$from-${to.fold("")(_.toString)}"))
    span("get", key)(IO.blocking(client.getObject(req.build()))
      .map { in =>
        val r = in.response()
        val ct = Option(r.contentType()).getOrElse("application/octet-stream")
        val meta = S3BlobStore.contentRange(r.contentRange()) match {
          case Some((a, b, t)) if range.isDefined => BlobMeta(ct, r.contentLength(), t, Some((a, b)))
          case _ => BlobMeta(ct, r.contentLength())
        }
        Some(meta -> fs2.io.readInputStream(IO.pure[java.io.InputStream](in), 64 * 1024, closeAfterUse = true))
      }
      .recover {
        case _: NoSuchKeyException => None
        case e: S3Exception if e.statusCode() == 416 => None // 範囲が中身の外
      })
  }

  def delete(key: String): IO[Unit] =
    span(
      "delete",
      key
    )(IO.blocking(client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build())).void)

  def copy(from: String, to: String): IO[Boolean] =
    span("copy", to, "aws.s3.copy_source" -> from)(IO.blocking {
      client.copyObject(CopyObjectRequest.builder().sourceBucket(
        bucket
      ).sourceKey(from).destinationBucket(bucket).destinationKey(to).build())
    }.as(true).recover { case _: NoSuchKeyException => false })

  /** 中身を読まずに確かめる（HEAD）. */
  override def exists(key: String): IO[Boolean] =
    span("head", key)(IO.blocking(client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build()))
      .as(true).recover {
        case _: NoSuchKeyException => false
        case e: S3Exception if e.statusCode() == 404 => false
      })

  /** SDK でファイルに直接書き出す（既にあれば消してから）. */
  override def download(key: String, to: Path): IO[Boolean] =
    span("download", key)(IO.blocking {
      java.nio.file.Files.deleteIfExists(to.toNioPath)
      client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build(), to.toNioPath)
    }.as(true).recover { case _: NoSuchKeyException => false })

  /** この接頭辞のものをすべて消す（spiwakawaka のリポジトリの削除など）. */
  def deletePrefix(prefix: String): IO[Unit] =
    span("delete_prefix", prefix)(IO.blocking {
      val it = client.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).build())
      it.contents().forEach(o => client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(o.key()).build()))
    }.void)

  /** バケットがなければ作成する（開発環境向け。本番では事前作成を推奨）。 */
  def ensureBucket: IO[Unit] =
    IO.blocking {
      try client.headBucket(HeadBucketRequest.builder().bucket(bucket).build())
      catch case _: NoSuchBucketException => client.createBucket(CreateBucketRequest.builder().bucket(bucket).build())
    }.void
}

object S3BlobStore {

  private val ContentRange = "bytes (\\d+)-(\\d+)/(\\d+)".r

  /** Content-Range（bytes 0-99/1234）を (開始, 終了, 全体) に. */
  private[storage] def contentRange(v: String | Null): Option[(Long, Long, Long)] =
    Option(v).flatMap(ContentRange.findFirstMatchIn(_)).map(m =>
      (m.group(1).toLong, m.group(2).toLong, m.group(3).toLong)
    )

  def resource(cfg: S3Config): Resource[IO, S3BlobStore] =
    Resource
      .fromAutoCloseable(IO.blocking {
        S3Client
          .builder()
          .endpointOverride(URI.create(cfg.endpoint))
          .region(Region.of(cfg.region))
          .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
            cfg.accessKey,
            cfg.secretKey
          )))
          .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(cfg.pathStyle).build())
          .httpClientBuilder(ApacheHttpClient.builder())
          .build()
      })
      .map(new S3BlobStore(_, cfg.bucket))
}
