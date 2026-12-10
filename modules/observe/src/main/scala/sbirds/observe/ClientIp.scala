package sbirds.observe

import cats.effect.IO
import com.comcast.ip4s.{Cidr, IpAddress}
import org.http4s.Request
import org.typelevel.ci.CIString

/** 要求を送ってきた人の IP の決め方（レート制限・アクセスログ・スパンで同じ見方をする）. */
object ClientIp {

  /**
   * 直接つないできた相手から X-Forwarded-For を右（近いほう）へたどり、信じるプロキシ（trusted）でない最初の IP にする
   * （クライアントが勝手に書いた左側の値は使わない）. 相手が分からなければ None.
   */
  def of(req: Request[IO], trusted: List[Cidr[IpAddress]]): Option[String] =
    req.remote.map(_.host).map { peer =>
      val forwarded = req.headers.get(CIString("X-Forwarded-For")).toList.flatMap(_.toList)
        .flatMap(_.value.split(',')).map(_.trim).filter(_.nonEmpty).reverse
      val hops = peer.toString :: forwarded
      hops.find(h => IpAddress.fromString(h).forall(ip => !trusted.exists(_.contains(ip)))).getOrElse(hops.last)
    }

  /** 接続元だけ（X-Forwarded-For は見ない）. */
  def peer(req: Request[IO]): Option[String] = req.remote.map(_.host.toString)
}
