package sbirds.http

import cats.effect.IO
import sbirds.shared.{AppError, ErrorCode}

/** 処理の結果（失敗は利用者に見せる AppError: エラーコードと文言）. サービスの操作の戻り値. */
type Res[A] = IO[Either[AppError, A]]

object Res {
  def ok[A](a: A): Res[A] = IO.pure(Right(a))
  def fail[A](e: AppError): Res[A] = IO.pure(Left(e))

  /** 失敗の結果. detail を省くとコードの既定の文言. */
  def fail[A](code: ErrorCode, detail: String | Null = null): Res[A] = IO.pure(Left(AppError(code, Option(detail))))
  def fromOption[A](o: Option[A], f: => AppError): Either[AppError, A] = o.toRight(f)
}
