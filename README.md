# sbirds-lib

sbirds シリーズ（skea・stui・sruru など）で共通に使う部品です。Scala 3・http4s・doobie・Scala.js（Scalactive）。

## 使い方

各サービスの `build.sbt` から、GitHub のリポジトリを直接参照します（タグで版を決める）。

```scala
lazy val sbirdsLib = sys.env
  .get("SBIRDS_LIB")
  .map(p => file(p).getCanonicalFile.toURI)
  .getOrElse(uri("https://github.com/Ondeoma/sbirds-lib.git#vX.Y.Z"))   // 使うタグ（`tools/sbirds lib-bump <タグ>` で全サービスを上げる）
lazy val libObserve = ProjectRef(sbirdsLib, "observe")
```

手元の sbirds-lib を変えながら試すときは、`SBIRDS_LIB=../sbirds-lib sbt …` のように手元のディレクトリを指します。

## 変更点

参照を上げるサービスが気にすること（API の形は変えていない。既定の挙動だけが変わる）。

### v0.5.55（アプリの切り替えの一覧を画面に収める）

- `parts/AppSwitcher.st`: 一覧が画面からはみ出す分を、横にずらす（狭ければ幅も縮める）。ボタンが画面の左のほうにあるときは `:left="true"` にする。
- `sbirds.web.Dom.keepInside(el)`: 開いた一覧などを画面の内側に収める（`parts/EmojiPicker.st` から移した）。

### v0.5.54（MCP のツールで大きなファイルを上げる）

- `sbirds.mcp.McpUploads`: ファイルを上げるツールの共通の部品。渡し方は 2 つ。
  - `data` に base64（小さなファイル。中身が AI の文脈を通るので、数十 KB まで）。
  - `data` を省くと、期限付き（15 分）の券と curl を返す。AI がそれを実行して `PUT /mcp/uploads` に送る（中身は文脈を通らない）。
  - 券（`X-Upload-Ticket`）は、送り先・ファイル名・期限・呼び出し元の Authorization を `SecretBox` で暗号化したもの。サーバーに状態を持たない。
    権限は、受けたときに REST の側でもう一度確かめる。期限の間は同じ送り先に何度でも使える。
  - 組み込み: `McpServer.routes(host) <+> uploads.routes`。全体の本文の上限（`BodyLimit`）では、`/mcp` に `McpCaller.MaxBodyBytesWithFiles`、
    `/mcp/uploads` にファイルの上限を許す。前段のリバースプロキシの本文の上限にも注意する。
- `McpCaller.uploadStream`・`putStream`: 中身をメモリに溜めずに、内部の REST に送る。

### v0.5.40（絵文字 1 つの判定）

- `sbirds.shared.Emoji.isOne`: 絵文字 1 つか（肌の色・ZWJ でつないだもの・旗・キーキャップを含む. 文字を混ぜたもの・2 つ並べたものは断る）。
- `sbirds.shared.TextFold`: 表記ブレを吸収した比べ方（全角・半角（NFKC）、英字の大小、カタカナ・ひらがな）。`TextFold.contains(text, q)` で候補を絞る。DB の側は `sbirds.db.Sql.folded`・`Sql.foldedLike`（同じ規則を SQL で行う）。`parts.Combo` の絞り込みもこれを使う。
- `sbirds.shared.MentionRank.sort`: メンションの候補の並べ替え（文脈で近い人〈担当・最近書いた人など〉を上に、打った文字で始まる名前を次に、自分をいちばん下に）。
- `sbirds.shared.RecentEmojiList`・`sbirds.web.RecentEmojis`・`sbirds.db.RecentEmojiStore`: 絵文字の選択画面の「最近」。利用者ごとにサーバー（`GET`・`POST /api/me/recent-emojis`. 各サービスの `RecentEmojiRoutes`）に覚え、端末をまたいで同じものを出す。端末の localStorage は写し。API の無いサービスでは端末の分だけを使う。
- `sbirds.web.Dom.composing`: 日本語などの変換中のキーか（変換を確定する Enter を、候補の選択・送信に使わないため）。`parts.Combo`・`parts.UserPicker` はこれで確定の Enter を無視する。
  絵文字を選ぶ欄の検索は各サービスの分類にない絵文字（🙇 など）も出すので、リアクションの受け付けはこれで確かめる（stui から移した）。

### v0.5.39（絵文字の「最近」）

- `parts/EmojiPicker.st`: 先頭に「最近」のタブを足した。選んだ絵文字（カスタム絵文字は `:名前:`）を `RecentEmojis` が新しい順に 24 個まで覚え、
  使ったものがあれば開いたときに「最近」を出す（無ければ今までどおり 1 つ目の分類）。削除したカスタム絵文字は出さない。
  - 覚える所はその端末の localStorage で、鍵は `sbirds.recentEmojis.<Observe.setUser の ID>`（人ごと. origin が違うのでサービスごとにも分かれる）。
  - `Observe.userId` を足した。`Observe.setUser` を呼んでいないサービスでは、端末に 1 つの扱いになる。

### v0.5.38（Markdown の読み取りの共通化・MCP のツールでファイルを受け取る）

- `sbirds.shared.MarkdownParse`（sharedJVM）: Markdown を本文（Tiptap の JSON）にする読み取りを skiwi から移した。表（行末の空白も可）・区切り線・
  入れ子のリスト・ToDo・取り消し線・URL の自動リンク・画像だけの行などを読む。`blocks(md, mermaid, inline)`・`doc(md, mermaid, inline)`。
  - `mermaid = false`（既定）では「```mermaid」を言語 mermaid のコードにする（図のノードがあるサービスだけ true）。
  - `inline` で行内の読み方を差し替えられる（stui は Slack の `<URL|文字>` を読む自前のものを渡す）。
  - skea・stui の `RichText.fromMarkdown` と skiwi は、これを使うように変えた（表が段落のまま保存されていた不具合の直し）。
- `McpCaller.fileData`・`McpCaller.upload`: ツールが base64（`data:` の形も可）で受け取ったファイルを読み、REST の添付の受け取りに
  multipart/form-data で渡す（権限・上限・監査は REST のまま）。名前は `filename*`（RFC 5987 の UTF-8）でも送る。
  ファイルを受け取るツールのあるサービスは `McpServer.Settings.maxBodyBytes = Some(McpCaller.MaxBodyBytesWithFiles)` にする（既定の 1MB では足りない）。
- `TempUpload.multipart`: 部分の名前は `filename*` があればそれを読む（`TempUpload.partFileName`. http4s の `Part.filename` は読まない）。
  ブラウザから届く `filename` の扱いは変わらない。

### v0.5.37（通知を押したときの開き方・本文のカスタム絵文字）

- 通知をクリックしたときの開き方を、個人設定で選べるようにした（`PushOpen`: `new` = 常に新しいタブ〈既定〉、`focus` = 開いている画面で切り替える）。
  - `PushRoutes` に `GET`・`PUT /api/push/prefs`（`{"open": "new" | "focus"}`）を足した。値は表 `push_pref`（`PushService.create` が
    `create table if not exists` で作る. 各サービスのマイグレーションは要らない）に人ごとに持つ。
  - `PushService.send` は本人の設定をペイロードの `open` に入れる。`templates/sw.js` は `open` を見て開き方を変える
    （`focus` のときは開いている画面に `sbirds-open` を送り、`Pwa.register` が受けて画面の中で切り替える. 答えが無ければ読み込み直す）。
    `open` の無い通知（自前で送るもの・前の版）は新しいタブで開く。
  - `parts.PushToggle`: 受け取っているときに「通知を押したとき: 新しいタブで開く／開いている画面で切り替える」を出す（クラス `push-open`）。
  - 各サービスは lib の参照を上げ、`tools/sbirds sync-scripts` で `sw.js` を配る。
- 本文（`.rich`）の `:name:` を、登録済みのカスタム絵文字なら画像にする（`CustomEmojis.renderIn`. `Rich.directive` が呼ぶ.
  コード・リンク・入力欄の中と未登録の名前は文字のまま）。画像はクラス `cemoji` で、`ImageZoom` の対象にしない。

### v0.5.36（MCP を sruru の OAuth で使う）

- `sbirds.auth.McpAccessTokens`・`McpGrant`: sruru が resource（RFC 8707）を指定されて出した MCP 用のアクセストークン（at+jwt）を確かめる
  （署名・iss・aud〈この MCP の URL〉・期限・スコープ「スラッグ:read/write」. HS 系・none は通さない）。
- `SessionAuthBase` に `mcpTokens`・`findOAuth` を足した（既定は None で、これまでと同じ）。渡すと、Bearer が JWT の形のときに確かめて
  `findOAuth` で持ち主を引く。MCP のツールが同じ Authorization で REST を呼ぶので、REST でも通る。
- `McpServer.Settings.oauth`（`OAuthResource`）: 渡すと `/.well-known/oauth-protected-resource`（と `…/mcp`）を出し、`/mcp` の 401 に
  `resource_metadata` を付ける（Claude のコネクタ・Claude Code が認可の入口を見つける）。渡さなければこれまでと同じ。
- 組み込み方と sruru の設定は `docs/mcp-oauth.md`。

### v0.5.35（数のない未読の印・プッシュ通知の数）

- `Badge.set(n, dot)`: `dot = true` で数が 0 のとき、数のない印を出す（題名に「(•) 」、タブのアイコンに小さな赤い丸、アプリのアイコンは `setAppBadge()`）。
  これまでの `Badge.set(n)` はそのまま使える。
- `PushMessage.badge`: アプリのアイコンに出す数（画面の Badge と同じ数え方で渡す. 0 なら消す. 省くと数のない印）。
  `templates/sw.js` は以前から `badge` を読む。

### v0.5.33（絵文字を選ぶ欄を内側に収める）

- `EmojiPicker`: 開いたとき、画面と、はみ出しを隠す親（スレッドの欄など）の内側に収める（狭ければ幅を縮め、横にずらす）。
  これまでは幅 320px のまま開き、狭い欄では切れていた。

### v0.5.32（エージェント専用アカウントの部品）

足しただけで、既存の API の形・挙動は変えていない。

- `sbirds.shared.AgentAccounts`: エージェント専用アカウント（skakapo などの AI エージェントが API キーで使う、ログインしないアカウント）の
  sub の接頭辞 `agent:`・判定・名前の確認・監査ログの経路（`via("mcp", sub)` は専用アカウントなら `agent-mcp`）。
  画面と共用の DTO（`AgentAccountDto`・`AgentKeyDto`・`CreatedAgentKeyDto`・`CreateAgentReq`・`UpdateAgentReq`・`CreateAgentKeyReq`）。
- `sbirds.db.AgentSql`: 利用者の表・API キーの表の名前を渡す SQL（作成・一覧・名前の変更と止める・参照のみのキーの発行と失効）。
  キーの表の権限の列は `readOnly`（既定 `scopes = {read}`）、利用者の表の not null の列は `extra` で足す。
- `sbirds.http.AgentAdminRoutes`: 管理画面の「エージェント」の API（`/api/admin/agents`、`…/{id}`、`…/{id}/keys`、`…/{id}/keys/{key}`）。
  キーはいつも参照のみで、値は発行の応答で一度だけ返す（保存はハッシュだけ）。管理者の確認・監査ログ・エラーコードは `Host` でサービスが渡す。
  期限を必須にするサービスは `maxKeyDays` を渡す（指定なし・超えたときはその日数）。
- `sbirds.web.parts.AgentAccountsAdmin`（`.st`）・`sbirds.web.AgentAccountsApi`: 上の API の画面（作成・名前・止める・キーの発行と失効）。
- `sbirds.mcp.McpServer.Host.hidesDenied(s)`: そのキーで tools/list に使えないツールを載せないか（既定は `Settings.hideDenied`）。
  専用アカウントは `isAgent` で true にし、変更するツールを一覧にも出さない。
- 使うサービスは、OIDC のログインで `agent:` の sub を断り、IdP との照らし合わせ（`IdpRevokeSql.subs`）から `AgentAccounts.Prefix` を外し、
  管理者の判定と利用者の一覧・管理者にする操作から専用アカウントを外す。

### v0.5.31（セッションの id_token の列を消す・チャットの本文などを lib にまとめる）

API の形が変わる（各サービスで直す）。v0.5.28 の「次の版で消す」の続き。

- `SessionSql` の `oldClaims` を消した。`claimsOf` は `sso_claims` だけを読む（`coalesce(sso_claims, id_token)` をやめた）。
  セッションの表に `id_token` の列が残っていると、その値はもう読まない（下の移し替えで移してから消す）。
- `AppNames.fromStored` は、前の版の ID トークン（JWT）の値もそのまま読める（害がないので残す）。
- 各サービスの移し替え（Flyway）の例。入れ替えの間に古い版が `id_token` に書いたセッションを、v0.5.28 と同じ形で
  `sso_claims` が空の行にだけ移し（読めない値は捨てる）、列を消す:
  ```sql
  do $$
  declare r record; p jsonb;
  begin
    for r in select token_hash, id_token from session where id_token is not null and sso_claims is null loop
      begin
        p := convert_from(decode(rpad(translate(split_part(r.id_token, '.', 2), '-_', '+/'),
               ((length(split_part(r.id_token, '.', 2)) + 3) / 4) * 4, '='), 'base64'), 'UTF8')::jsonb;
        update session set sso_claims = jsonb_strip_nulls(jsonb_build_object(
          'iss', p->'iss', 'aud', p->'aud', 'sub', p->'sub', 'sbirds_apps', p->'sbirds_apps', 'sbirds_app', p->'sbirds_app',
          'sbirds_logos', p->'sbirds_logos', 'sbirds_app_logo', p->'sbirds_app_logo'))::text
        where token_hash = r.token_hash;
      exception when others then
        null;
      end;
    end loop;
  end $$;
  alter table session drop column id_token;
  ```
  v0.5.28 の移し替えで `auth_time` も写したサービスは、ここでも同じく写す。
- 反映: 古い版（v0.5.30 まで）は `id_token` の列を読む・書くので、列を消した後は動かない。各サービスの全台をまとめて入れ替え、
  古い版を先に止めてから新しい版を起動する（複数台を順に入れ替えない）。

足した API:

- `sbirds.links.ChatPayloads`: Slack・Mattermost の本文（リンクの書式. `|` と `>` は全角にする）と Teams の Adaptive Card を作る。
- `SecurityHeaders.noStore(app, prefix = "api")`: `/api` の応答に no-store を付ける。
- testkit の `DbSuite.xaResource`: トランザクターから自分の fixture を組むときに使う（`xaFixture` もこれを使う）。
- `TempUpload.imageType(path)`: 一時ファイルの画像の種類を先頭の 16 バイトで決める（`ImageType.detect`. ファイルが無い・画像でなければ None）。
- `HttpParts.imageMediaType(contentType)`: 保存した画像を返すときの Content-Type（`ImageType.Raster` 以外・読めない値は PNG）。
- `HttpParts.imageStream(contentType, body, size, cache, csp)`: 保存した画像を Stream のまま返す（`imageMediaType`・Content-Length・nosniff. キャッシュは既定 1 日〈`private, max-age=86400`〉、CSP は渡したときだけ. `image` は配列・CSP・immutable のキャッシュ）。
- `Spa.scriptOnlyCsp(indexHtml, base, scripts, rum)`: スクリプトだけを縛る画面の CSP（default-src を持たない. base の後ろに script-src〈自分のサイト・ハッシュ・scripts・rum〉を付ける）。
- `RouteHelpers.uploadedImage(up, invalid)(f)`: `withUpload` で受け取った画像の種類（送られた種類と中身の両方を確かめる）を f に渡す。違えば invalid。
- testkit の `DbSuite.dbFixtures`・`withDbFixture(name, fixture)`: `xaResource` から組んだ自分の環境をスイートの fixture にし、それを使うテストを書く（DB が無ければ飛ばす）。
- testkit の `DbSuite.migrateRecreating(c)`: マイグレーションが適用済みの内容と食い違ったら、テスト用の DB（名前が `_test` で終わるもの）に限って作り直す（`migrate` の上書きに使う）。
- `sbirds.http.ServerTls`（`import sbirds.http.ServerTls.buildWithTls` して、Ember のサーバーの `.build` を `.buildWithTls` にする）:
  環境変数 `HTTP_TLS_CERT_FILE`・`HTTP_TLS_KEY_FILE` があれば TLS で待ち受ける（無ければ `.build` と同じ平文）。下の「TLS で待ち受ける」。
  使う側の Main は 1 行だけ直す（入れていないサービスは、環境変数を渡しても平文のまま）。

### v0.5.30（再認証・監査ログ・テストの土台を lib にまとめる）

足した API（今の API の形は変えていない）。

- `OidcLoginFlow.Host.reauth`: 真なら、画面が `prompt=login` で求めたときに IdP に `max_age=0` も付ける（本人にもう一度認証させ、auth_time を新しくする）。`OidcLoginFlow.withMaxAge` はその足し方。
- `SessionCookie.drop`・`SessionAuthBase.drop`: 要求の Cookie のセッションを消す（ログインし直したとき. 新しいセッションの Cookie で上書きする前に呼ぶ）。
- `sbirds.web.ApiError` に `code`（応答の `{"code": ...}`. 無ければ None）。`ApiError(status, message)` の形のパターンはそのまま使える（case class ではなくなった. 等しさは比べない）。
  `ApiBase.failed`（401 以外のエラーの応答をどう返すか. コードで画面の動きを変えるときに上書きする）・`reloginUrl`（再認証の URL）・`here`（今の画面の場所）。
- `sbirds.db.AuditLog`（監査ログの表の SQL. 表・利用者の表・対象の列〈vault_id・project_id など〉を渡す. `insert`・`list`・`purge`. 読んだ 1 件は `AuditLog.Entry`）と
  `sbirds.db.AuditLogStore[A]`（各サービスの ActivityStore. `audit`・`auditLog`・`purgeAudit`. 画面に返す形への変換 `dto` だけをサービスで書く）。db は doobie-postgres-circe に依存する。
- `NetGuard.Rejected.detail`（ログに出す詳しい理由. 宛先のホストも入れる）・`Webhook.logRejected`（断った宛先をログに出す）。
- 新しいモジュール `testkit`（`sbirds.testkit.DbSuite`: TEST_DATABASE_URL を読んでマイグレーションした DB をスイートで 1 つ使う土台. `withDb`・`dbCfg`・`xaFixture`.
  マイグレーションの仕方は `migrate`、トレースは `telemetry` を上書きする）。各サービスは Test のスコープだけで使う（`lazy val libTestkit = ProjectRef(sbirdsLib, "testkit")`・`.dependsOn(libTestkit % Test)`）。
- `templates/sw.js`: 画面（index.html）を取り直したときに、それが読む /assets だけを残し、前の版の /assets をキャッシュから消す（`tools/sbirds sync-scripts` で配る）。

サービス間の連携の利用者の取り違えを防ぐ（同じブラウザで、連携する側に A、連携される側に B でログインしていると、
B のトークンが A の連携として保存されていた）。sruru の sub はどのアプリにも同じ値なので、それで同じ人かを照らす。
**API の形が変わる（参照を上げるサービスは実装が要る）**。

- 連携される側（`sbirds.oauth`）:
  - `OAuthProvider.Host` に `account(uid): IO[Option[OAuthProvider.Account]]`（表示名と IdP の sub）と
    `tokenOwner(req, c, token): IO[Option[UUID]]`（そのクライアントに発行した有効なトークンの持ち主）を足した（どちらも既定なし）。
    利用者の表が app_user（id・sub・name）なら `account = oauth.account(uid)`（`OAuthCodeStore.account`. 形が違えば `AccountSql(...)` を渡す）、
    api_key の形なら `tokenOwner = oauth.keyOwner(Crypto.sha256(token), c.id)`（`OAuthKeyStore.keyOwner`）。
  - `login_hint`（連携を始めた利用者の sub）が来て、今ログインしている利用者の sub と違えば、許可の画面もトークンも出さず
    「別のアカウント（名前）でログインしています」の画面（403）を出す。ログインし直す道は `{loginPath}?returnTo=…&login_hint=…&prompt=select_account`。
    照合は、画面を出すとき・許可（POST）のとき（hidden の login_hint は CSRF の値に結び付けてある）・トークンを出すとき
    （認可コードに保存した `OAuthCode.loginHint` と、許可した利用者の sub. 違えば invalid_grant・`AccountMismatchDescription`）。
  - 許可の画面に「<名前> としてログインしています。許可すると、<名前> のアカウントで連携します」を必ず出す。
  - トークンの応答に拡張の項目 `sub`（持ち主の sub. `OAuthProvider.Token.sub`. 省けば `account` の値）を足した。
  - `POST /oauth/whoami`（クライアントの認証は Basic・フォームの `token`）: `{"active":true,"sub":…}` か `{"active":false}`。トークンの中身は返さない。
    RateLimit.standard では public の枠で数える。
  - `OAuthCode` に `loginHint`、`OAuthCodeStore` は `oauth_code.login_hint` を読み書きする。**各サービスに
    `alter table oauth_code add column if not exists login_hint text` の移し替えが要る**（null を許すので、古い版と同時に動いても壊れない）。
- 連携する側（`sbirds.links`）:
  - `OAuthLink`: `LinkRoutes` が使う連携先の型（`LinkClient` と `GoogleLink`）。`LinkSite.link` は `Option[OAuthLink]` を返す（`Option[LinkClient]` を返す今の実装はそのまま通る）。
  - `GoogleLink`（`GoogleConfig.fromEnv` は `GOOGLE_CLIENT_ID`・`GOOGLE_CLIENT_SECRET`）: Google の API に利用者ごとにつなぐ。許可のときの refresh token を暗号化して
    `integration_token` に保存し、呼ぶとき（`call`）に 1 時間のアクセストークンに替えて覚える。取り消されていたら保存を消して `LinkFailure.Expired`。
  - `LinkSite.subOf(uid): IO[Option[String]]`（利用者の IdP の sub. 既定なし）。`LinkRoutes` は、連携を始めるときに `login_hint` として渡し、
    トークンを受け取ったときに応答の `sub` と照らす。違えば相手のトークンを失効させて保存せず、`result=account_mismatch` で戻す
    （`LinkRoutes.AccountMismatch`。画面の文言は `sbirds.shared.LinkResult.accountMismatchMessage(相手の名前)`. 画面〈Scala.js〉からも使える）。相手が古い版で `sub` を返さなければ確かめずに保存する。
  - `LinkClient.authorizeUrl` に `loginHint`、`LinkClient.exchange` に `expectedSub` を足し、`exchange` の戻り値を `LinkClient.Exchanged`
    （`Connected`・`Failed`・`AccountMismatch`）にした（Boolean ではなくなった）。`LinkClient.revoke`・`owner`（`/oauth/whoami` への問い合わせ）・`verifyStored`。
  - `LinkAccountCheck.run(links, subOf)`: 保存済みのトークンを 1 件ずつ相手に問い合わせ、連携を始めた利用者と違うものを失効させて消す（起動の 2 分後と、以後 24 時間ごと）。
    消したら `SBL-1009` をログに出す。相手が古い版で入口が無い・届かないときは何も消さない。各サービスは Main で `.background` などで動かす。
  - `IntegrationTokenStore.tokens(provider)`・`deleteTokenIf(uid, provider, tokenEnc)`。
- `TokenResponse.sub`（トークンの応答の `sub`）、`sbirds.db.AccountSql`（利用者の表から表示名と sub を読む SQL）、
  `LibErrorCode.LinkAccountMismatch`（SBL-1008）・`LinkStoredMismatch`（SBL-1009）・`LinkCheckFailed`（SBL-9701）。

既定の挙動が変わるもの。

- `NetGuard.Rejected.Internal`・`Unresolvable` の文言（message）に宛先のホスト・IP を入れない（「内部のアドレスにはつなげません」「ホストを名前解決できません」）。
  `Webhook.post`・`postReading`・`StuiClient.postHook` が断ったときは、宛先をログにだけ出す（送信の結果に残る文言には入れない）。

### v0.5.29（各サービスの重複を lib にまとめる）

足した API（今の API の形は変えていない）。

- `sbirds.links.Webhook.postReading`: `post` と同じ判定で、応答の本文の先頭（`maxBody` バイト）も返す（`Webhook.Delivery`）。応答の text を返信に使うときなど。
- `sbirds.links.Webhook.Wording`: `post`・`postReading` の結果の文言（宛先を断ったとき・410・つながらないとき）を差し替える。既定は今までの文言。
- `sbirds.shared.Html.unescape`（escape の逆と `&nbsp;`・`&#x27;`）・`Html.text`（タグを除いた短い表示）。
- `sbirds.shared.Bytes.format`（1.2 KB など. 画面とサーバーで共通）。`sbirds.web.Formats.bytes` はこれを呼ぶ。
- `sbirds.auth.OAuthToken.request`・`send`・`basic`: トークンの入口への POST（認可コード・refresh token・client credentials・JWT bearer の共通. 本文の上限・タイムアウト付き）。応答は `sbirds.auth.TokenResponse`（access・refresh・scope・expiresIn・idToken. `expiresAt`）、失敗は文言（相手の error_description まで. 例外の文は入れない）。`LinkClient.exchange` もこれを使う。
- `sbirds.links.LinkRoutes`・`LinkSite`: 連携の入口（`/api/integrations/{連携先}/connect`・`callback`・`connection`）。サービスごとに違う所（連携先・ログインの確かめ方・戻り先・設定が無いときの応答・連携した後にすること）は `LinkSite` に書く。結果は戻り先に `integration=…&result=…`（connected・denied・error、state が無い・期限切れは `expiredResult`）を付ける。
- `sbirds.links.LinkTitles`: 貼られたリンク先の名前を本人の連携でまとめて引き、ttl（既定 60 秒）のあいだ覚える（`LinkTitles.Query` に API・送る配列・応答の配列・1 件の読み方・ID）。
- `sbirds.links.RemoteJson.run`: 自分で持ったトークンで兄弟のサービスの JSON の API を呼ぶ（失敗は (状態, 文言). 接続できなければ 502 で、理由は渡したエラーコードでログにだけ出す）。
- `StuiClient.send`（失敗を `LinkFailure` で返す. 文言をサービスで決めるとき）・`createHook`・`deleteHook`・`channels` の timeout、`StuiClient.outcome`（notify の決まった文言）・`postHook` の `icon`（icon_emoji）と `timeout`・`postHookText`（本文の Markdown を自分で作ったとき）・`hookBody`（受信 Webhook の本文. 送信を自分で行うとき）。
- `IntegrationTokenStore` を継げるようにした（テストで DB を使わない版を作るため）。`links` は `http` に依存する。

既定の挙動が変わるもの（連携）。

- `StuiClient.notify`: title・url が空なら送らない（stui は空と無しを同じに扱う）。
- `StuiClient.postHook`: 送り先を確かめるクライアントが断ったとき（`NetGuard.Rejected`）は Skip（送り直さない）。

既定の挙動が変わるもの。

- `SafePath.isLocal`・`orElse`: バックスラッシュをどこにあっても断る（前は先頭の `/\` だけ. ブラウザは途中の `\` も `/` と読み替えうる）。

足した API（認証の骨組み・セッションの SQL・RouteSupport・CSP）。

- `sbirds.db.SessionSql`: 画面のセッションの表とログインの途中の状態の表の SQL（`IdpRevokeSql` と同じく、表・列の名前を渡す）。
  `create`（extra でほかの列も入れる）・`userId`・`owner`（利用者の表と join して 1 回で読む. 読む列・使えるかの条件を渡す）・`claimsOf`（`coalesce(sso_claims, id_token)`）・
  `delete`・`deleteUser`・`purge`（期限切れのセッションと keepMinutes を過ぎた途中の状態）・`saveState`・`takeState`（stateMinutes 以内に 1 回だけ）。
- `sbirds.db.SessionTxStore`: `TxStore` に `sessionClaims`・`deleteSession`・`saveLoginState`・`takeLoginState` を足したもの（UserStore が継ぐ. `sessions` で SessionSql を使う）。
- `sbirds.http.SessionAuthBase[P]`・`SessionBackend[P]`: SessionAuth の骨組み（Bearer の API キーなら `findKey`、無ければ Cookie で `findSession`。`bearer`・`fromRequest`・`appNames`・`revoke`）。
  `strictBearer` は形の違う Bearer を Cookie を見ずに断るか。Bearer 以外の渡し方は `keyOf` を上書きする。`SessionAuthBase.mcp(req, 見出しの名前)` は MCP からの呼び出しか。
- `RouteHelpers` に `err`・`fail`（見出しを足すときは上書き）・`respond`・`okJson`・`withUser`（操作した人をトレースとログに載せる）。
- `sbirds.http.Res`（`type Res[A] = IO[Either[AppError, A]]` と `Res.ok`・`fail`・`fromOption`）。サービスは `export sbirds.http.Res` で使う。
- `sbirds.http.TimeZones`（`Default`＝Asia/Tokyo・`DefaultZone`・`of(名前)`. 読めなければ既定）。
- `HttpParts.text`（文字列の応答. circe の Encoder に取られない. charset を付けないときは None）・`HttpParts.html`（csp・no-store も付けられる）。
- `Spa.pageCsp`（画面の CSP. idp・img・afterImg・frameAncestors・formActionLast でサービスごとの違いを渡す）・`Spa.origin`・`Spa.httpOrigin`（http の IdP のときだけそのオリジン）。
- `Errors.recovered`（MessageFailure は badBody の 400、それ以外は unexpected の 500. where を渡すと cause を付けずにその文言だけをログに出す）。

足した API（CSV・ファイルの受け取り・画像・小さな部品）。

- `sbirds.shared.Csv`: CSV の読み書き（画面とサーバーで共通）。`parse`（空の行も含む）・`parseNonBlank`・`parseNumbered`（行の始まりの行番号付き）は BOM を外し、CRLF・LF・CR のどれでも読む。
  `cell`（要るときだけ "..." で囲む）・`quoted`（いつも囲む）・`line`（CRLF 付きの 1 行）・`render`（BOM 付きのファイル）・`Bom`。
  数式に見える値（タブ・CR・LF で始まる値と、先頭の空白を除いて = + - @ と全角の ＝ ＋ － ＠ で始まる値. -5・+1.5 のような数そのものは除く）は先頭に ' を付ける（`protect`・`formulaLike`）。読み戻すときに外すのは `unprotect`。
- `sbirds.http.TempUpload`: `receive`（本文を一時ファイルに受け取り、上限・大きさ・ハッシュ〈MessageDigest の名前〉を渡す. 超えたら Left(max)）・`receiveOr`（超えたら渡したエラー）・
  `multipart`（multipart/form-data の 1 つのファイルを一時ファイルに受け取る. 失敗は `TempUpload.Failure`）・`fileName`（パスの区切り・制御文字〈NUL・改行など〉・文字の向きを変える文字を _ にして 200 文字まで）・`contentType`。受け取ったファイルは `sbirds.http.Upload`。
- `RouteHelpers.withUpload`（失敗のコードは `uploadCodes` を上書きして渡す. `TempUpload.Codes`）・`bodyLimited`（上限を掛けて読む. 超えたら `bodyTooLarge` のコード）・`withImage`（本文の画像を受け取り、種類を先頭のバイトで決める）・`imageOr`（保存した画像の応答. 無ければ渡したコード）。
- `BodyLimit.TooLarge`・`BodyLimit.limited`（`request` の TooLarge 版）。
- `sbirds.shared.ImageType`（`detect`: 先頭のバイトで PNG・JPEG・GIF・WebP を見分ける. `Raster`: その 4 種類）・`HttpParts.image`（画像の応答. nosniff・`default-src 'none'` の CSP・キャッシュ）。
- `HttpParts.contentDisposition`（RFC 6266. filename* に RFC 5987 の UTF-8 と、ASCII にした filename を併記する. ascii で filename を指定できる）・`HttpParts.rfc5987`。
- `sbirds.auth.TtlCache`（ttl のあいだ覚え、max を超えたらまとめて忘れる. forget・clear で世代を進め、忘れる前に読み始めた値は書き戻さない. `lookup`・`putAll` でまとめて扱う）・
  `sbirds.auth.TokenCache`（発行元が期限を決める値を、期限の margin 前まで使い回す. `get`・`getOrIssue`・`forget`）。依存の少ない auth に置く。
- 既定の挙動が変わるもの: `RouteHelpers.body` は、読み取りの途中の `BodyLimit.TooLarge` を `bodyTooLarge`（既定は SBL-1005 の 413）の応答にする（前は bodyInvalid の 400）。
- `sbirds.web.IsoDates`（ISO 8601 の文字列の日時を端末の時刻で: `dateTime`・`time`・`ago`・`span`. Timestamp なら `Dates`）。
- `sbirds.shared.FractionalIndex`（並び順の fractional index. `between`・`after`. lo >= hi のときは lo の後ろに置く）。
- `sbirds.http.Gate`（ノードの中の同時数の上限. `streaming` は応答の本文を流す間だけ数える）・`sbirds.http.KeyedGate`（鍵ごとの同時数. `guard`・`tryRun`）。

### v0.5.28（ID トークンを持たない）

API の形が変わる（各サービスで直す）。

- ID トークンそのものはセッションに持たない。持つのは `LoginResult.sessionClaims`（`AppNames.claimsOf`. iss・aud・sub とアプリの名前・ロゴだけの JSON）。
  読むのは `AppNames.fromStored`（`SessionCookie.appNames` が使う. 前の版が持った ID トークンも読める）。
- `OidcClient.logoutUri(postLogout)`・`OidcLoginFlow.logoutRedirect(oidc, postLogout, fallback)`: `id_token_hint` を渡さず、`client_id` で知らせる。
  `OidcClient.MaxIdTokenHint` を消した。
- `SessionCookie.revoke(req)(delete: Array[Byte] => IO[Unit]): IO[ResponseCookie]`（ID トークンを返さない）。
- `Csrf.Policy` の `hostFallback`・`trustFetchSite` を消した（Origin・Referer は PUBLIC_URL のオリジンとだけ照合する. 両環境の本番に別名が無いことを確かめた）。
- `Env.bindHost(devLogin)` の前の名前（legacy. `HTTP_BIND` など）を消した。`BIND_HOST` だけを読む。
- `Identity.authTime`（ID トークンの `auth_time`）を足した。再認証を求めるときは、認可の要求に `max_age` を付け（`authorizationUri` の extra）、戻ってきた `authTime` を確かめる。
- 各サービスの移し替え（Flyway）の例。複数台を順に入れ替える間も古い版が動くよう、`id_token` の列は消さずに空にし、
  要る項目を新しい列 `sso_claims` に移す（古い版が入れ替えの間に書いた `id_token` は、次の版で列ごと消す）:
  ```sql
  -- ID トークンそのものを持たず、アプリの一覧・アカウントの確かめに要る項目（iss・aud・sub・sbirds_*）だけを sso_claims に持つ.
  -- 古い版と同時に動く間も壊れないよう、id_token の列は残して空にする（次の版で消す）
  alter table session add column sso_claims text;
  do $$
  declare r record; p jsonb;
  begin
    for r in select token_hash, id_token from session where id_token is not null loop
      begin
        p := convert_from(decode(rpad(translate(split_part(r.id_token, '.', 2), '-_', '+/'),
               ((length(split_part(r.id_token, '.', 2)) + 3) / 4) * 4, '='), 'base64'), 'UTF8')::jsonb;
        update session set sso_claims = jsonb_strip_nulls(jsonb_build_object(
          'iss', p->'iss', 'aud', p->'aud', 'sub', p->'sub', 'sbirds_apps', p->'sbirds_apps', 'sbirds_app', p->'sbirds_app',
          'sbirds_logos', p->'sbirds_logos', 'sbirds_app_logo', p->'sbirds_app_logo'))::text, id_token = null
        where token_hash = r.token_hash;
      exception when others then
        update session set id_token = null where token_hash = r.token_hash;
      end;
    end loop;
  end $$;
  ```
  読むときは `select coalesce(sso_claims, id_token) …`（入れ替えの間に古い版が id_token に書いたセッションも、`AppNames.fromStored` で読める）。
  次の版で、残った id_token を同じ SQL で移してから `alter table session drop column id_token;` を足し、読み取りを sso_claims だけに戻す（v0.5.31 で済み）。

### v0.5.27（移す前の挙動を保つための切り替えを消す）

API の形が変わる（下の引数を渡しているサービスは、その引数を外す）。どれも一番厳しい値に揃えた。

- 消した引数・メンバー（挙動は変わらない）:
  - `OAuthProvider.Settings` の `loginRedirectNoStore`・`backNoStore`・`revokeNoStore`（前から読んでいない。その応答には常に `Cache-Control: no-store`）。
  - `Csrf.Policy.allowHeaderless`（Cookie の付いた要求に Origin・Referer・Sec-Fetch-Site が 1 つも無ければ断る）。
  - `PushStore` の `keepOwner`（別のユーザーの端末は常に上書きしない）。
  - 使われていなかった `Csrf.guard`・`Errors.handleRoutes`・`OAuthProvider.metadata`。
  - `Csrf.Policy.safeMethods`・`Csrf.SafeWithOptions`・`Csrf.Policy.headerOnly` の第 2 引数（確かめないのは GET・HEAD だけ。`Csrf.safe(req)` は Policy を取らない）。
- 消した引数・メンバー（応答の細部が変わる）:
  - `RouteHelpers.bodyKeepsAppError`（常に true）。本文の読み取りの途中の `AppError` はそのコードの応答になる
    （例: chunked などで `BodyLimit` の上限を超えたとき、`bodyInvalid` の 400 ではなく 413）。
  - `OAuthProvider.Settings` の `formValue`（トークン・失効のフォームの空の値は「無い」として扱う。前後の空白は削らない）。
    `grant_type` が空なら `unsupported_grant_type` ではなく `invalid_request`。
  - `OAuthProvider.Settings` の `invalidScopeDescription`・`grantTypeMissing`（文言を `OAuthProvider.InvalidScopeDescription`
    「このクライアントに許していないスコープです」・`OAuthProvider.GrantTypeMissing`「grant_type を指定してください」に決めた。
    invalid_scope の戻りには常に error_description が付く）。
  - `OidcLoginFlow.StateCookie` の `hashed`・`clear`・`checkWithoutCode` と `OidcLoginFlow.Clear`（Cookie には state の SHA-256 を入れる・
    code が無くても先に Cookie と照合する・照合できた後は結果によらず Cookie を消す）。更新の途中のログイン（前の版が state そのものを入れた Cookie）はやり直しになる。
  - `SecurityHeaders.Policy` の `keepExisting`（常に true。ルートが自分で付けたヘッダーは上書きしない）・`cspHtmlOnly`・`frameOptionsHtmlOnly`
    （常に false。HTML 以外の応答にも CSP・X-Frame-Options を付ける）。
  - `PushRoutes` の `deviceLimit`（端末の数で断らず、`PushStore` の `maxPerUser`〈既定 20 台〉で古いものから消す）。
- そのほかの変更:
  - `OidcClient`: 署名が合わないときは、JWKS と一緒に discovery も取り直す（取り直しは今までどおり `minRefetch` に 1 回まで）。
    IdP が新しい署名の方式（`id_token_signing_alg_values_supported`）を出し始めても、各サービスを再起動しなくてよい。
  - `PushStore`: 2 つ目の引数に `Option[SecretBox]` を取り、VAPID の秘密鍵を暗号化して持つ（前の版の平文は起動のときに書き直す）。
    鍵が決まっていない（開発用の乱数の鍵など）なら `None` を渡す（平文のまま）。
  - `IceConfig`: 既定の STUN を空にした（外部の公開 STUN に参加者の IP を渡さない）。本番は `ICE_SERVERS`・`TURN_URLS` で自前のものを渡す。
    無いときは `warning` を起動のときに出す。

### v0.5.26（JWS の方式の一覧と ML-DSA）

- `Jose`・`JwsAlg` を足した。JWS の署名・検証と JWK の読み書きを 1 か所にまとめ、方式は `JwsAlg` の一覧から選ぶ（RS256/384/512・ES256/384/512・EdDSA・ML-DSA-44/65/87）。
  - ML-DSA（FIPS 204. 量子耐性）は JOSE の下書き（draft-ietf-cose-dilithium）の形: alg `ML-DSA-65` など、JWK は `kty: AKP` と `pub`。
  - JWK に `alg` があれば header の alg と一致を必須にした。一覧に無い方式・none は断る。
- `Jws.verify` は公開鍵の方式を `Jose.verify` に任せる（HS* だけ自分で確かめる）。ML-DSA の id_token・知らせも確かめられる。
- `OidcClient.logoutUri`: 2048 文字を超える id_token（ML-DSA など）は `id_token_hint` に入れず、`client_id` だけで知らせる（v0.5.28 からは常に `client_id` だけ）。
- `DevIdp`・`FakeIdp` で方式を選べる（`DEVIDP_ALG`・`new FakeIdp(alg = JwsAlg.MlDsa65)`）。

### v0.5.25（秘密の値の暗号化の v2）

API の形が変わる（呼ぶ所を直す必要がある）。

- `SecretBox` の `encrypt`・`decrypt` に、文脈（`SecretBox.context(表, 列, 行の鍵)`）を渡す。書くのは v2（HKDF・AAD・鍵の ID）で、v1 も読む。
- `new SecretBox(secret, salt, previous)`: previous に前の secret（`SecretBox.previous(APP_SECRET_PREVIOUS)`）を渡すと、前の鍵の値も読める。
- `SecretRewrap.run`: 起動のときに、平文の列を暗号化して移し（`Plain`）、前の形式・前の鍵の値を今の鍵の v2 に書き直す（`Column`. bytea も可）。
- `SecretBox.hash`・`reveal`・`maskUrl`・`unmaskUrl`、`LinkClient.tokenContext` を足した。
- `LinkClient` の integration_token は、文脈を付けて暗号化する（`SecretRewrap.IntegrationToken` で書き直す）。
- APP_SECRET は `SecretBox.checkSecret`（32 文字以上）で確かめ、満たなければ起動しない。

### 次の版（v0.5.17 の次）

- `NetGuard.Policy.of(true)` は「どこでも」ではなく `Allow.Private`（社内のネットワークは許し、loopback・link-local〈クラウドのメタデータ〉は断る）。
  手元（localhost）の相手へ送る試験・開発は、`Policy.allowList(List("127.0.0.1"), Allow.Private)` のように名指しするか、`Policy.allowAll` を明示する。
- `NetAddress`: IPv6 は `2000::/3` だけを外のアドレスにした（未割り当て・文書用の `2001:db8::/32` は Local）。SIIT の `::ffff:0:a.b.c.d` も中の IPv4 で判定する。
- `Csrf`: `cookieAuth` は Bearer 以外の Authorization（Basic など）でも確かめる。Origin・Referer・Sec-Fetch-Site が 1 つも無い要求は、
  Cookie が付いていれば断る。`hostFallback` はスキームも比べる。`devLocalhost` は `[::1]`・`*.localhost` も通す。
- `OAuthProvider`: https では CSRF の Cookie を `__Host-<service>_oauth_csrf`（Path=/）にした（http の開発では前の名前）。
  ログインへの 302・redirect_uri への 302・失効の応答に、常に `Cache-Control: no-store` を付ける。
  `Host.limit` の既定は本文を 64KB まで（`OAuthProvider.MaxFormBytes`）。`Settings.csrf` に `Csrf.Policy` を渡すと、許可・拒否の POST でオリジンも確かめる。
- `McpServer.Settings.maxBodyBytes` の既定は 1MB（`McpServer.DefaultMaxBodyBytes`。None で前の挙動）。
- `PushStore` は別のユーザーの端末を上書きしない。`maxPerUser` の既定は `Some(20)`（前の挙動は `maxPerUser = None`）。
  `PushService.send` は 1 人の端末へ 4 台ずつ並行して送る。失敗は `SBL-9301`・`SBL-9302` でログに出る。
- `HttpTelemetry` の利用者の IP（`client.address`）の既定は接続元だけ。プロキシの後ろでは `HttpTelemetry(app, traced, HttpTelemetry.trustedClientIp(proxies))`
  のように、`RateLimit` と同じ信じるプロキシの一覧を渡す（見方は `sbirds.observe.ClientIp` に 1 つにした）。
- `RouteHelpers.body`: 読めない本文の応答には項目の場所（`.title` など）だけを入れ、パーサーの文言はログにだけ出す。
- `Log.report`: 詳細の改行などの制御文字を空白にする。`Database.migrateWithRetry` のログは JDBC の URL と DB のユーザー名を伏せる。
- `Jws.verify` に `allowed`（受け付ける alg）を足し、`OidcClient` は IdP の `id_token_signing_alg_values_supported` で絞る。
- `JdkWebSocket` は受け取った順にフレームを積む（並行の Dispatcher で順序が入れ替わり得た）。
- `SecretBox.checkSecret`（32 文字以上か）を足した。各サービスの設定の読み取りで APP_SECRET に使う。
- IdP（sruru）で使えなくなった利用者を、サービスで止める部品を足した（足しただけで、今の API は変えていない。組み込み方は「IdP で使えなくなった利用者を止める（サービスの組み込み方）」の節）:
  `sbirds.auth.UserEvents`・`UserEvent`・`UserEventHandler`・`IdpDirectory.status`・`IdpStatus`、`sbirds.http.UserEventRoutes`・`UserReconciler`、
  `JobLock.acquireIfFree`・`JobLock.once`（同じノードでも延長しないリース）、`OidcClient.checkSignature`。エラーコード `SBL-1006`・`SBL-1007`・`SBL-9401`〜`SBL-9403`。
  `http` は `db` に依存するようになった（`UserReconciler` が `JobLock`・`Periodic` を使う）。
  各サービスに重なって書かれていた所を lib にまとめた: `UserEventRoutes.optional`・`UserReconciler.optional`（OIDC を使うときだけつなぐ・動かす）、
  `sbirds.db.IdpRevokeSql`（止める・戻す・sub の一覧の SQL。表と列の名前だけを渡す）、テスト用の偽の IdP `sbirds.devidp.FakeIdp`
  （発見の文書・JWKS の HttpApp と、知らせの JWT を作る。サービスは build.sbt で `libDevidp % Test` に依存して使う）。
- `OidcClient`: 鍵（kid）が見つからないときの JWKS の取り直しは、60 秒に 1 回まで（`OidcClient.create(cfg, http, minRefetch)` で変えられる）。
  偽の kid の JWT で IdP に JWKS を取らせ続けられないようにするため。IdP の鍵を入れ替えた直後は、最大 60 秒、新しい鍵の ID トークン・知らせを断る。
- ファイルを分けた（パッケージ・名前は同じ）: `Oidc.scala` → `OidcTypes`・`IdToken`・`Jws`・`OidcClient`、`Crypto.scala` → `Crypto`・`ApiKeys`・`SecretBox`、
  `Push.scala` → `PushStore`・`PushMessage`・`PushService`。HTML のエスケープは `sbirds.shared.Html`、手元のホストの判定は `sbirds.shared.LocalHost` に 1 つにした。

## モジュール

| ProjectRef の名前 | パッケージ | 中身 |
|---|---|---|
| `sharedJVM` / `sharedJS` | `sbirds.shared` | 日時（Timestamp）、エラーの応答（ErrorDto）、エラーコード（ErrorCode・AppError・LibErrorCode）、戻り先のパスの確認（SafePath）、WebRTC の ICE サーバー（`IceServer`） |
| `observe` | `sbirds.observe` | OpenTelemetry（ログ・メトリクス・トレース）、コード付きのログ（`Log.report`） |
| `http` | `sbirds.http` | エラーの応答とログ（`Errors`）、IP ごとの回数の制限（`RateLimit`・`RateLimitConfig`）、環境変数（`Env`）、画面の配信（`Spa`）、ヘルスチェック（`Health`）、TLS の待ち受け（`ServerTls`）、JDK の WebSocket のクライアント（`JdkWebSocket`. ノード間の転送用）、セキュリティのヘッダー（`SecurityHeaders`）、本文の上限（`BodyLimit`）、CSRF の確認（`Csrf`）、Routes の共通部分（`RouteHelpers`・`HttpParts`・`Cookies`）、セッションの Cookie（`SessionCookie`）、OIDC のログインの流れ（`OidcLoginFlow`）、WebRTC の ICE・TURN の設定（`IceConfig`）、IdP からの利用者の変更の受け口（`UserEventRoutes`）と 1 日 1 回の照らし合わせ（`UserReconciler`）、アイコンの sruru との連携（`AvatarSync`. sruru のアプリの設定を読み直し、連携中は上げたアイコンを sruru に送る） |
| `db` | `sbirds.db` | 接続のプールとマイグレーション（`Database`・`DbConfig`）、定期的な処理（`Periodic`）、送信待ちの表（`OutboxResult`・`Outbox`）、リース（`JobLock`）、SQL の部品（`Sql`）、ストアの共通部分（`TxStore`）、ノード間の通知（`PgBus`. LISTEN/NOTIFY）、複数台の構成のノードの登録（`Cluster`・`ClusterConfig`・`ClusterStore`）、変更履歴の読み位置（`GapCursor`・`SeenWindow`）、全ノードで共有する回数（`SharedCounter`）、監査ログ（`AuditLog`・`AuditLogStore`）、最近使った絵文字（`RecentEmojiStore`. 表 `user_recent_emoji` は各サービスのマイグレーションで作る）、アイコンの sruru との連携の今の値と app_user の SQL（`IdpAvatar`） |
| `net` | `sbirds.net` | SSRF 対策: アドレスの判定表（`NetAddress`）、宛先の確認と、確かめた IP にそのままつなぐクライアント・ソケット（`NetGuard`） |
| `auth` | `sbirds.auth` | OIDC のクライアント（署名の検証あり）、暗号（Crypto・ApiKeys・SecretBox）、アプリの表示名（`AppNames`）、sruru の利用者の検索（`IdpDirectory`. まだログインしていない人を先に登録して、共有・メンバーの候補に出す。`status` で使えなくなった人の照らし合わせ。`avatarSync`・`putAvatar`・`deleteAvatar` でアイコンの連携）、利用者の変更の知らせの確かめ（`UserEvents`）とサービスの処理（`UserEventHandler`）、トークンの入口への POST（`OAuthToken`） |
| `oauth` | `sbirds.oauth` | OAuth の提供側（認可コード + PKCE）: 許可の画面・トークン・失効（`OAuthProvider`）、クライアントの設定（`OAuthClient`）、認可コードと発行した API キーの保存（`OAuthCodeStore`・`OAuthKeyStore`） |
| `push` | `sbirds.push` | Web Push（VAPID）による通知、購読の API（`PushRoutes`） |
| `mail` | `sbirds.mail` | SMTP でのメールの送信。`MailContent`（段落・ボタン・コード・注意書き・見出し・変更の前後（長い値は行の差分）・引用）から、文字の本文と HTML の両方を作る。`Mail.thread` で同じスレッドにまとめる |
| `storage` | `sbirds.storage` | S3 互換のオブジェクトストレージ（`BlobStore`・`S3BlobStore`。範囲を指定した読み出し・ファイルへの書き出し・接頭辞での削除・トレースのスパンつき）・保存の前のウイルスチェック（`ScanningBlobStore`・`ClamdScanner`） |
| `links` | `sbirds.links` | 兄弟のサービスとの OAuth 連携（トークンの保存 `IntegrationTokenStore`・許可の画面への URL・コードとの交換・失効・トークンでの呼び出し `LinkClient`）、連携の入口 `LinkRoutes`、リンク先の名前 `LinkTitles`、stui への投稿（DM・チャンネル・受信 Webhook `StuiClient`）、署名（HMAC-SHA256）付きの Webhook の送信（`Webhook`）、自分で持ったトークンでの呼び出し `RemoteJson` |
| `mcp` | `sbirds.mcp` | MCP のサーバーの枠: JSON-RPC の振り分け（`McpServer`）、ツールの定義（`McpTool`・`McpSchema`）、REST API の内部呼び出し（`McpCaller`. 添付を読む `download`）、画像・ファイルを返す結果（`McpTool.contents`・`McpContent`. 大きな画像は縮める） |
| `devidp` | `sbirds.devidp` | 開発用の OIDC プロバイダ（`DevIdp`）と、テスト用の偽の IdP（`FakeIdp`） |
| `testkit` | `sbirds.testkit` | テスト用の部品（Test のスコープだけで使う）: DB を使うテストの土台（`DbSuite`） |
| `web`（Scala.js） | `sbirds.web` | PWA・観測（RUM）・モーダル・ルートの補助・アプリの表示名（`AppNames`）、sruru で使用中のアカウントに合わせる・切り替える（`Sso`）、この端末の設定と画面の色（`LocalPrefs`・`ThemeSwitch`）、日時の表示（`Dates`）、`.st` の部品（`sbirds.web.parts`: `Modal`・`PushToggle`・`AccountSwitcher`（ユーザーのメニューに置くアカウントの切り替え）・`AppSwitcher`（ヘッダーに置くアプリの切り替え. sruru のポータルと同じ一覧を `/api/sso/apps` から読む）・`Combo`・`DialogHost`・`ToastHost`・`UserPicker` など） |

## 共通の部品の使い方

サービスの `build.sbt` には次を足します（`db`・`net` を使うとき）。

```scala
lazy val libDb = ProjectRef(sbirdsLib, "db")
lazy val libNet = ProjectRef(sbirdsLib, "net")
// db: .dependsOn(core, libObserve, libDb)   api: .dependsOn(…, libNet)
```

### DB（`sbirds.db`）

接続のプール・マイグレーション（`Database`）・リース（`JobLock`）・SQL の部品（`Sql`）・トランザクションの共通部分（`TxStore`）です。使う側は `import sbirds.db.*` を足します。
`job_lock` の表のマイグレーションは各サービスに置きます。サービス固有の SQL の部品（`AliveWindow` など）と JSON の列の型（`Codecs`）は各サービスに残します。

```scala
import sbirds.db.*

Database.migrate(cfg.db)                                  // IO[Int]
Database.transactor(cfg.db)                               // 既定: SQL ごとのトレースあり
Database.transactor(cfg.db, telemetry = false)            // skorimako（自分が観測の受け口）
Database.transactor(cfg.db, startWithoutDb = true)        // skereru（DB が無くても起動を続ける）
Periodic.run(2.minutes, 1.hour, ErrorCode.PurgeFailed)(lock.exclusive("purge", 50.minutes)(purge))
final class TaskStore(xa: Transactor[IO]) extends TxStore(xa) { … tx(…) … Sql.whereAnd(conds) … Sql.like(q) … }
// ノード間の通知（LISTEN/NOTIFY. skiwi・stiti）. 切れている間の通知は失われるので、onConnect で状態を取り直す
val bus = new PgBus(cfg.db, xa)                           // ログのコードを替えるときは PgBus(cfg.db, xa, 自分のコード, 自分のコード)
bus.publish("channel", "payload")                          // 8000 バイト未満
bus.subscribe(List("channel"), onConnect = resync)((ch, payload) => handle(payload))   // IO[Nothing]
// 複数台の構成（skiwi・stiti）. NODE_URL・NODE_ID・CLUSTER_SECRET を読む. 表 cluster_node は各サービスで作る（Cluster.scala の説明）
val cluster = ClusterConfig.fromEnv().map(_.map(c => new Cluster(c, new ClusterStore(xa))))
cluster.loop((before, now) => rebalance(now))               // IO[Nothing]. 停止時は cluster.leave
// 定期処理を 1 ノードだけで動かす. 持ち主はノードの名前（Env.nodeId: NODE_ID か、ホスト名と乱数. 起動時に 1 回だけ読む）
val lock = new JobLock(xa, sbirds.http.Env.nodeId)
```

#### 複数台の構成での注意（ノードのメモリに持つもの）

- 定期的な処理（期限切れの削除など）は `JobLock` で 1 ノードだけが動かす（表 `job_lock` は各サービスのマイグレーションで作る）。
  ノードのディスクを片付ける処理だけは各ノードで動かす。
- ノードのメモリの覚え（トークン・一覧など）を変更のときに忘れるなら、`PgBus` でほかのノードにも知らせる（skakapo の `CacheNotice`）。
  知らせを受ける接続が切れていた間の知らせは失われるので、`onConnect` で全部忘れる。
- 総当たりを防ぐ回数（パスワードの失敗など）は、ノードのメモリでなく `SharedCounter`（表 `rate_counter`）で数える。
- 画面への知らせ（SSE）を DB の変更履歴から作るときは、番号の順にコミットされるとは限らないので `GapCursor`（番号の表）・
  `SeenWindow`（時刻で読み直す表）で読む（smohua・skawau の `EventFeed`）。

```scala
// 変更履歴: where id > ${c.last} or id = any(${c.pending.toArray}) order by id limit 1000
val (next, fresh) = cursor.advance(rows.map(_.id), nowMillis)      // fresh: 初めて読んだ番号（これだけを配る）
// 通知: where at > now() - 窓 を毎回読み、初めての行だけを配る
val (seen2, freshIds) = seen.advance(rows.map(_.id), nowMillis)
// 全ノードで共有する回数（窓は最初に数えたときから）. 窓の過ぎた行は purge で消す
val counter = new SharedCounter(xa)
counter.hit(s"link-password:$id", 15.minutes)   // IO[Int]. 今の窓の回数
counter.count(key)                              // 数えずに読む
```

#### マイグレーションの再試行（`Database.migrateWithRetry`）

各サービスの Main は、起動の最初にこれを呼びます。

```scala
n <- Database.migrateWithRetry(cfg.db, notReady = ErrorCode.DatabaseNotReady)   // サービスのコードでログに出す
n <- Database.migrateWithRetry(cfg.db)                                          // サービスにコードが無ければ SBL-9201
Database.migrateWithRetry(cfg.db, attempts = 60, every = 2.seconds, notReady = …)  // 既定は 60 回・2 秒おき
```

- つながらない・接続先がプライマリでない（SBL-9202）・切り替わりで適用が失われた（SBL-9203）は、`notReady` のコードでログに出して再試行する。
- DB の今の状態と合わない（`MigrationConflict`. SBL-9204。列・表がすでにあるなど）と、Flyway の検証の失敗（`FlywayValidateException`. チェックサムの違いなど）は、
  何度やっても同じなので、再試行せずにそのコードでログに出して止まる。
- 移行の SQL と `flyway_schema_history` の行は 1 つのトランザクションでコミットする（`Database.flyway` の説明）。

### プッシュ通知の購読の API（`sbirds.push.PushRoutes`）

認証と本文の読み取りは、各サービスの `RouteSupport` のものを `Host` として渡します。

```scala
final class PushRoutes(store: PushStore, push: PushService, protected val sessions: SessionAuth) extends RouteSupport { self =>
  private val host = new sbirds.push.PushRoutes.Host {
    def authed(req: Request[IO])(f: UUID => IO[Response[IO]]) = self.authed(req)(s => f(s.user.id))
    def interactive(req: Request[IO])(f: UUID => IO[Response[IO]]) = self.sessionOnly(req)(s => f(s.user.id))
    def body[A: Decoder](req: Request[IO])(f: A => IO[Response[IO]]) = self.body[A](req)(f)
  }
  val routes = new sbirds.push.PushRoutes(store, push, host,
    notAllowed = ErrorCode.PushServiceNotAllowed, invalid = ErrorCode.PushSubscriptionInvalid).routes
}
```

「別のユーザーの端末を上書きしない」（変えられない）と「古いものから消す」（`maxPerUser`。既定 20 台）は `PushStore` が受け持ちます。
2 つ目の引数は、lib の `PushService` か、VAPID の公開鍵の文字列です（自前の送信の仕組みを持つ skorimako は `push.publicKey` を渡す）。

### 観測のリソース（版・環境。`sbirds.observe.Telemetry`）

`Telemetry.resource(service, version, runtime)` は、OpenTelemetry のリソースに次を付けます（`OTEL_RESOURCE_ATTRIBUTES` に同じキーがあればそちらが優先）。

| 属性 | 値 |
|---|---|
| `service.version` | 引数の version（空なら `dev`）。各サービスの Main は、jar の manifest の `Implementation-Version`（`<名前>.app` のパッケージ ＝ `<名前>-app.jar`）→ 起動時の `APP_VERSION` → `dev` の順で決める |
| `service.namespace` | `sbirds` |
| `deployment.environment.name` | `DEPLOY_ENV`（例: `production`・`staging`・`preview`・`development`。`preview` は sweka のプレビューで、DEV_LOGIN も使える）。なければ `DEV_LOGIN=true` のとき `development`、どちらもなければ付けない |

本番・検証の環境では `DEPLOY_ENV` を設定します（skorimako のエラーの集約は環境ごとに種類を分けるので、値を変えると別の種類として数え直しになる）。

配布物（`scripts/dist.sh`）の jar の manifest には、次の版が入ります。

- 本体の jar（`<名前>-<モジュール>.jar`。このリポジトリのモジュール）: `Implementation-Version` に
  - `dist.sh` を動かすときに `APP_VERSION` があればその値
  - なければ `<build.sbt の version から -SNAPSHOT を除いたもの>-<コミットの 12 桁>`。作業ツリーに未コミットの変更（追跡していない新しいファイルを含む）があれば末尾に `-dirty`。
    例: `0.1.0-1a2b3c4d5e6f`・`0.1.0-1a2b3c4d5e6f-dirty`（skorimako はこの 12 桁をコミットとしてリンクにする）
  - git が無い・リポジトリでないときは入れない（警告を出す。起動時の `APP_VERSION` か `dev` になる）
- sbirds-lib の jar（`sbirds-<モジュール>.jar`）: そのソースの `git describe --tags --always --dirty`（GitHub のタグを参照していれば `v0.5.9`、
  `SBIRDS_LIB` の手元の sbirds-lib なら `v0.5.9-2-g1a2b3c4-dirty` など）
- どの jar にも `Implementation-Title`（jar の名前から `.jar` を除いたもの）を入れる。外から持ってきた依存の jar はそのまま写す

### ファイルの保存先（`sbirds.storage`）

```scala
S3BlobStore.resource(cfg.s3).evalTap(_.ensureBucket)          // Resource[IO, S3BlobStore]. 設定は S3Config
store.get(key)                                               // 全体. IO[Option[(BlobMeta, Stream[IO, Byte])]]
store.get(key, Some((from, Some(to))))                       // 範囲（HTTP の Range. 終了が None なら最後まで）. 範囲が外なら None
store.exists(key)                                            // 置いてあるか（S3 は HEAD. 既定の実装は get で読み始める）
store.download(key, path)                                    // ファイルに書き出す. 元がなければ false
s3.deletePrefix(prefix)                                      // 接頭辞のものをすべて消す（S3BlobStore だけ）
```

`BlobMeta` の `size` は返す中身の大きさ、`total` は全体の大きさ、`range` は返した範囲（両端を含む）です。範囲を扱えない `BlobStore`
（テスト用の実装など）は、範囲を指定しても全体を返します（`range` が None）。`BlobMeta(contentType, size)` は全体を返すときの形です。
`S3BlobStore` の読み書きは、トレースのスパン（`s3.put`・`s3.get`・`s3.delete`・`s3.copy`・`s3.head`・`s3.download`・`s3.delete_prefix`）になります。

#### 保存の前のウイルスチェック（ClamAV）

```scala
val scan = ScanConfig.fromEnv(Env.opt)                       // Either[String, Option[ScanConfig]]. CLAMAV がなければ None
val store = ScanningBlobStore.wrap(s3, scan)                 // put の前に clamd で調べる（設定がなければ s3 のまま）
ScanningBlobStore.check(ClamdScanner(cfg), cfg.onFail, path, "名前") // BlobStore を通さずに保存するところ
```

| 環境変数 | 意味 |
|---|---|
| `CLAMAV` | clamd の `host:port`（INSTREAM で送る）。なければ調べない |
| `CLAMAV_ON_FAIL` | clamd につながらないとき。`reject`（既定。SBL-9501 の 503 で断る）か `allow`（SBL-9502 をログに出して保存する） |
| `CLAMAV_MAX_MB` | これより大きいファイルは調べずに保存する（既定 100）。clamd の `StreamMaxLength` 以下にする |

- ウイルスが見つかったら保存せず、`AppError`（SBL-1101、422）にする。`Errors.handle` を通せば、コード付きの応答とログになる。
- ファイルは少しずつ送り、メモリに読み込まない。`copy` は調べ済みの中身を写すだけなので調べない。

### 環境変数（`sbirds.http.Env`）

`Config.scala` で `import sbirds.http.Env.*` して、`opt`・`int`・`enabled`・`required`・`long`・`disabled`・`bool(name, default)`・`list` で読みます。
`list` はカンマと空白のどちらでも区切ります。

待ち受けるアドレスは `bindHost(devLogin)` で読みます（`Either[String, Host]`。Config の for の中で `bind <- bindHost(devLogin)`）。

- `BIND_HOST` があればその値（IP アドレスかホスト名。それ以外は Left）。
- 無ければ、開発用のログインのときは `127.0.0.1`（外から届かないように）、それ以外は `0.0.0.0`（`Env.Loopback`・`Env.AnyHost`）。

### TLS で待ち受ける（`sbirds.http.ServerTls`）

入口（traefik）→ アプリ・ノードどうし（`NODE_URL`）の通信を TLS にするときに使う（sbirds-deploy の `internal_tls.app`）。

```scala
import sbirds.http.ServerTls.buildWithTls
EmberServerBuilder.default[IO].withHost(cfg.bindHost).withPort(...).withHttpApp(httpApp).buildWithTls   // .build の代わり
```

| 環境変数 | 意味 |
|---|---|
| `HTTP_TLS_CERT_FILE`・`HTTP_TLS_KEY_FILE` | 証明書（PEM。鎖でもよい）と秘密鍵（PEM の PKCS#8 か PKCS#1 の RSA）のファイル。両方とも無ければ平文。片方だけ・読めないときは SBL-9801 をログに出して起動しない |
| `HTTP_TLS_HOST` | TLS で待ち受けるアドレス（無ければ `BIND_HOST`） |
| `HTTP_PLAIN_HOST` | TLS のとき、同じポートで平文でも待ち受けるアドレス（`127.0.0.1` など。同じ機械の中のヘルスチェック・管理の API 用）。無ければ平文では待ち受けない |

- TLS 1.3・1.2 だけ、暗号は前方秘匿性のある AEAD だけ。証明書は起動のときに読む（入れ替えたら起動し直す）。
- `HTTP_TLS_HOST` と `HTTP_PLAIN_HOST` は重ならないアドレスにする（`0.0.0.0` と `127.0.0.1` は同じポートで重なる。VM の IP と `127.0.0.1` にする）。
- 外へつなぐ HTTP のクライアント（Ember・JDK）は JVM の信頼（`cacerts`）で相手を確かめる。内部の CA は OS の信頼に入れる
  （Ubuntu の JDK は `update-ca-certificates` が `/etc/ssl/certs/java/cacerts` を作り直す）。lib では信頼を足さない。
  JDK の `cacerts` が OS の信頼と別のもの（コンテナのイメージの JDK など）は、`-Djavax.net.ssl.trustStore` で、内部の CA を足した truststore を渡す。

### 画面の配信とヘルスチェック（`Spa`・`Health`）

```scala
// バックエンドのパスの決め方は2通り: startsWith（/api で始まる）と firstSegment（最初の区切りが api）
Spa.routes(dir, Spa.startsWith("api", "auth", "hooks", "mcp", "oauth"))
Spa.routes(dir, Spa.firstSegment("api", "auth", "mcp", "healthz"),
  notFound = Errors.respond(ErrorCode.PageNotFound),
  finish = (req, r) => r.putHeaders("Content-Security-Policy" -> csp))      // 画面の CSP を付けるサービス
Spa.indexHtml(dir).map(Spa.inlineScriptHashes)                               // CSP に載せる 'sha256-…'
Spa.routes(dir, Spa.startsWith("api"), appNames = sessions.appNames)         // PWA の manifest の名前を sruru の表示名にする
Spa.manifest(dir, sessions.appNames)                                         // Spa.routes を使わないサービスは、これを前に足す

Health.routes(Database.isPrimary(xa), s"ok ${cfg.nodeId}", e => Log.report(ErrorCode.HealthCheckFailed, "", e))
Health.routes(Database.ping(xa))                                             // プライマリかは見ないサービス
```

`appNames` を渡すと、`/manifest.webmanifest` の `name`・`short_name` を、ログイン中の人に見せる表示名（sruru に登録したアプリの名前。グループごとの上書きを反映済み）にして返します。ログインしていないときは、ファイルのままです。ブラウザが Cookie を付けて manifest を取りに来るよう、`index.html` の `<link rel="manifest">` に `crossorigin="use-credentials"` を付けます。`sw.js` は manifest を覚えません。

### セキュリティのヘッダーと本文の上限（`SecurityHeaders`・`BodyLimit`）

既定（`Policy()`）は nosniff・`X-Frame-Options: DENY`・`Referrer-Policy: strict-origin-when-cross-origin` を付け、応答に CSP が無ければ
何も読み込ませない CSP（`StrictCsp`）を付けます。ルートが自分で付けたヘッダー（より厳しい CSP・X-Frame-Options など）は上書きしません。
HTML 以外の応答にも付けます。サービスごとの今の値は引数で渡します。

```scala
// skakapo・skotare・skuaka
SecurityHeaders.app(SecurityHeaders.Policy(hsts = SecurityHeaders.hsts(cfg.api.cookieSecure)))(httpApp)
// 値が違うサービス（stui の例）
SecurityHeaders(SecurityHeaders.Policy(hsts = SecurityHeaders.hsts(https), referrer = Some("same-origin"),
  csp = Some(SecurityHeaders.FrameCsp)))(routes)
// 要求ごとに変える（smohua の埋め込み用の /f/…）
SecurityHeaders.routesWith(req => if embeddable(req) then embedPolicy else policy)(routes)

// 本文の上限: 要求ごとの上限（None なら掛けない）と、超えたときのエラー
BodyLimit(req => Some(if isUpload(req) then maxUpload else 2L * 1024 * 1024), (_, _) => AppError(ErrorCode.RequestTooLarge))(routes)
BodyLimit.request(req, max)(new TooLarge(max))                               // 1つのルートの中で掛ける（skawau）
```

`BodyLimit` は、読んでいる途中で超えると `tooLarge` の `AppError` を投げます。ルートが受け止めなければその応答（413 など）になるので、
`EntityLimiter.EntityTooLarge` を外側で読み替える処理は要りません。

### 回数の制限の設定（`RateLimitConfig`）

```scala
rate <- RateLimitConfig.fromEnv()   // RATE_LIMIT_AUTH（20）・RATE_LIMIT_PUBLIC（120）・TRUSTED_PROXIES・RATE_LIMIT_NODES（1）. 誤りは Left(文言)
// 全サービス共通の数え方（IP ごと・1分あたり）. サービスは、追加で数えるパスと対象から外すパスだけを渡す
RateLimit.standard(routes, rate, ErrorCode.TooManyRequests)()
RateLimit.standard(routes, rate, ErrorCode.TooManyRequests, clock) { b =>
  val submit = b.counter(submitPerMinute)                                          // サービス独自の枠
  {
    case RateLimit.Path("hooks" :: _) => b.skip                                    // 対象から外す
    case RateLimit.Path("api" :: "rooms" :: _ :: "join" :: Nil) => b.public        // 追加で数える
    case req @ RateLimit.Path("api" :: "public" :: "forms" :: _ :: "responses" :: Nil) if req.method == Method.POST =>
      b.public ++ submit                                                           // 枠を重ねる
  }
}
```

`standard` の数え方（ログインしなくても届く入口だけを数える）:

| 枠 | パス |
|---|---|
| auth（`RATE_LIMIT_AUTH`。既定 20） | `/auth/…`・`/oauth/authorize` |
| public（`RATE_LIMIT_PUBLIC`。既定 120） | `/oauth/token`・`/oauth/revoke`・`/api/public/…` |
| 数えない | それ以外（ログインした人・API キーの API、`/mcp` など） |

`extra`（2つめの引数）は共通の数え方より先に見ます。上限を超えたら 429（`code`）と `Retry-After` を返します。

数えるのは各ノードのメモリです。複数台の構成では、前段のロードバランサーが振り分けるノードの数を `RATE_LIMIT_NODES` に設定すると、
1 台あたりの上限をその数で割ります（切り上げ。`b.counter(…)` の独自の枠も同じ）。ラウンドロビンでは 1 つの IP の要求が各ノードにほぼ均等に届くので、
全体の上限が設定の値に近くなります（設定しないと、全体ではノードの数だけ増えます）。ノードが止まっている間は、全体の上限がその分だけ厳しくなります。
総当たりを防ぐ回数のように正確に数えたいものは、`SharedCounter`（DB）で数えます。
数え方が別のサービス（sruru）は、`RateLimit(routes, trusted, code)(rules)`・`RateLimit.keyed` に、どのカウンタで数えるかを全部渡します。

### 戻り先のパスの確認（`sbirds.shared.SafePath`）

画面（Scala.js）からも使えます。`isLocal`・`orElse(p, default)` は「/ で始まり // でなく、バックスラッシュと制御文字がない」、
`isStrict`・`of(s, default)` は使える文字を URL の文字だけに絞った版です（サービスごとに、今使っているほうを選びます）。

### SSRF 対策（`sbirds.net`）

「内部のアドレスを許す」設定の環境変数は各サービスが読み、`Policy` にして渡します。

```scala
import sbirds.net.NetGuard
import sbirds.net.NetGuard.{Allow, Policy, Rejected}

NetGuard.check(url, Policy.publicOnly)                         // IO[Either[Rejected, Unit]]（文言は r.message か自分で）
NetGuard.isAllowed(url, Policy.of(cfg.webhookAllowPrivate))    // IO[Boolean]. true なら社内まで（Allow.Private. loopback・メタデータは断る）
Policy(Allow.Private, hosts = Set("git.example.internal"))     // 社内は許すが loopback・メタデータは許さない（skea）
Policy.allowList(Env.list("PROBE_ALLOW_INTERNAL"))             // Either[String, Policy]. 内部のうち、書いたホスト名・IP・CIDR だけ許す（skotare）
NetGuard.client(Policy.of(cfg.webhookAllowPrivate))            // Resource[IO, Client[IO]]. 確かめた IP にそのままつなぐ. リダイレクトは追わない
NetGuard.client(policy, timeout = 30.seconds, maxResponseHeaderSize = Some(64 * 1024))   // 応答のヘッダーの上限（ほかは configure = _.with…）
NetGuard.pick(host, addrs, policy).map(NetGuard.socketFactory(_))  // 名前を自分で引くとき（JavaMail の mail.smtp.socketFactory など）
NetAddress.isInternal(ip)                                      // 判定表だけ使うとき
```

### CSRF の確認（`sbirds.http.Csrf`）

Cookie のセッションで状態を変える要求が、自分の画面から送られたものかを確かめます。確かめ方は `Csrf.Policy` で選びます。
既定（`Policy(publicUrl)`）がいちばん厳しく、ほかの引数は確かめ方を緩める向きの切り替えです。
確かめないのは GET・HEAD だけです（OPTIONS も確かめる）。

| 引数 | 既定 | 意味 |
|---|---|---|
| `origin` | （必須。`headerOnly` では None） | 自分のオリジン（PUBLIC_URL）。Sec-Fetch-Site が same-site・cross-site なら断る。Origin（なければ Referer）が自分のオリジンでなければ断る（`null` も断る）。どれもなければ、Cookie の無い要求だけ（ブラウザ以外として）通す |
| `header` | None | 画面が付ける専用のヘッダー（`X-Skaka` など）。Some なら、それがない要求を断る |
| `devLocalhost` | false | 開発中（DEV_LOGIN）だけ true: http の手元のホスト（localhost・127.0.0.1・[::1]・*.localhost。ポートは何でも）も自分の画面として扱う |

「どの要求を確かめるか」（Cookie のセッションのときだけ・Bearer でなければいつも、など）は認証の作りで決まるので、各サービスが決めます。

```scala
// オリジンの照合を全体に掛ける（Bearer の Authorization がなく、セッションの Cookie がある更新系だけ. stui・skorimako）
val csrf = Csrf.Policy(cfg.publicUrl, devLocalhost = cfg.devLogin)
Csrf.routes(csrf, Csrf.cookieAuth(cfg.cookieName), ErrorCode.CrossSiteRequest, skip = req => isIngest(req))(routes)
// 認証の中で確かめる（skea・skawau）
if s.isSession && Csrf.foreign(req, csrf) then err(ErrorCode.CrossSiteRequest) else f(s)
// 専用のヘッダー（skaka・skakapo・skotare・skuaka・skereru・sruru）
private val csrf = Csrf.Policy.headerOnly("X-Skakapo")
if !bearer && Csrf.foreign(req, csrf) then err(ErrorCode.CrossSiteRequest) else …
Csrf.fromOwnScreen(req, csrf)        // メソッドを見ない版（ログアウト・開発用のログインなど、ログインしていない人の更新にも使う）
Csrf.Policy(cfg.publicUrl).withHeader("X-Skaka")   // 両方を確かめる（ヘッダーのサービスを厳しくするとき）
```

### MCP のサーバーの枠（`sbirds.mcp`）

各サービスの `McpRoutes.scala` に共通していた部分です。`build.sbt` に `lazy val libMcp = ProjectRef(sbirdsLib, "mcp")` を足し、`api` の `dependsOn` に加えます。

枠（`McpServer`）が受け持つこと: Bearer の確認の流れ（401 と `WWW-Authenticate: Bearer realm="<name>"`）、本文の解析（読めなければ 400・-32700）、
まとめての呼び出しの上限（既定 20 件。超えたら 400・-32600。一部だけ処理することはしない）、`initialize`・`ping`・`tools/list`・`tools/call`・
`resources/list`・`prompts/list` の振り分け（知らないメソッドは -32601、知らないツールは -32602）、通知（id なし）には返さない（202）、
参照のみのキーで変更するツールを呼んだら `isError` の結果、ツールの例外は `toolFailed` のコード付きでログに出し、利用者には「内部エラー（コード）」だけを返す（例外の文は返さない）。
ツールの中身・説明の文・キーの確認はサービスに残ります。

```scala
import sbirds.mcp.{McpCaller, McpServer, McpTool}
import sbirds.mcp.McpSchema.*          // schema・str・int・bool・strs・obj・need・s・withArgs・asText

final class McpRoutes(api: HttpRoutes[IO], sessions: SessionAuth, publicUrl: String) extends Http4sDsl[IO] {
  // POST /mcp と GET・DELETE /mcp（405）は McpServer. 固有のパスは <+> で足す（host がツールの一覧を使うので lazy val）
  lazy val routes: HttpRoutes[IO] = McpServer.routes(host) <+> HttpRoutes.of[IO] {
    case GET -> Root / "api" / "endpoints" => getEndpoints()
  }

  private type Caller = McpCaller          // REST API を、呼び出し元のキーで内部から呼ぶ（Right は JSON、Left は「403 文」の形）
  private type Tool = McpTool[Caller]
  private def Tool(name: String, description: String, schema: Json, readOnly: Boolean, destructive: Boolean = false)(
    run: (Caller, ACursor) => McpTool.Result
  ): Tool = McpTool(name, description, schema, readOnly, destructive)(run)

  private val tools: List[Tool] = List(
    Tool("get_me", "自分の情報。", schema(Nil), readOnly = true)((call, _) => call(Method.GET, McpCaller.path("api", "me")).asText),
    …
  )

  private lazy val host = new McpServer.Host[AuthSession, Caller] {
    val settings = McpServer.Settings("stui", toolFailed = ErrorCode.McpToolFailed)
    val tools = McpRoutes.this.tools
    def session(req: Request[IO], auth: Authorization) = sessions.fromRequest(Request[IO](Method.GET, Uri.unsafeFromString("/mcp")).putHeaders(auth))
    def unauthorized = Errors.respond(ErrorCode.McpApiKeyRequired)          // WWW-Authenticate は枠が付ける
    def context(req: Request[IO], auth: Authorization, s: AuthSession) = new McpCaller(api, auth, List("X-Stui-Mcp" -> "1"))
    def canWrite(s: AuthSession) = s.canWrite
    def instructions(s: AuthSession) = "stui（チームのチャット）の…"
  }
}
```

`Settings` で渡す差: `version`（serverInfo）、`maxBatch`・`batchTooLarge`（上限と文）、`maxBodyBytes`（/mcp だけの本文の上限。既定 1MB）、
`readOnlyDenied`（参照のみのキーのときの文）、`hideDenied`（tools/list に使えないツールを載せない。既定 true）、`failure`（例外のときに返す文）、
`parallelReads`（変更するツールを含まないバッチを並行して処理する数）。
`Host` で差し替えられるもの: `refuse(s)`（キーは有効だが MCP は使わせない。skorimako の取り込み専用のキー）、
`denied(s, tool)`（スコープで決めるサービス。`McpTool` の `scope` を使う）。ツールに持ち主の情報も渡すサービスは、文脈の型 C を自分の `Ctx(call, me)` にします。
`McpCaller` の引数: 足すヘッダー・`timeout`（終わらない応答を区切る）・`build`（要求の組み立て。文字列をそのまま本文にするサービス）。

### 画面の共通部品（`sbirds.web`・`sbirds.web.parts`）

lib の web モジュールは Scalactive のプラグインを有効にしていて、`.st` の部品を `modules/web/src/main/scalactive/sbirds/web/parts/` に置けます
（生成される object は `sbirds.web.parts.<名前>`）。タグは Scala の名前として解決されるので、サービス側は自分の `parts` パッケージから export すれば、
既存の `.st`（`import <svc>.web.parts.*`）を変えずに `<Modal>`・`<PushToggle />` と書けます。見た目（クラス名）は各サービスの `frontend/style.css` のままです。

```scala
// modules/web/src/main/scala/<svc>/web/parts/Lib.scala
package stui.web.parts
export sbirds.web.parts.{Modal, PushToggle}

// Store.scala など（呼び出し側の Prefs.get・Theme.set・Theme() はそのまま）
object Prefs extends sbirds.web.LocalPrefs("stui")                       // localStorage の鍵は "stui.<key>"
object Theme extends sbirds.web.ThemeSwitch(Prefs)                       // 選択肢に絵文字を付けないサービスは ThemeSwitch(Prefs, ThemeSwitch.Plain)

// Fmt.scala（Fmt.dateTime(t)・Fmt.ago(t) はそのまま使える. t は sbirds.shared.Timestamp）
object Fmt { export sbirds.web.Dates.{ago, dateTime}; … }
```

| 部品 | 中身 |
|---|---|
| `parts.Modal` | モーダルの枠（`Props(onClose, wide, xwide, slot)`。背景のクリックか Esc で閉じる。クラスは `modal-bg`・`modal`・`modal wide`・`modal xwide`） |
| `parts.PushToggle` | プッシュ通知のオン・オフと、通知を押したときの開き方（`Pwa` を使う。クラスは `push-toggle`・`push-open`・`muted small`・`error small`） |
| `parts.NotifyPrompt` | 通知を許可してもらう案内（`Props(prefs, text)`。押すと通知の許可とプッシュ通知の購読をまとめて行う（`Pwa.allowNotifications`）。まだ許可を聞いていないときと、プッシュ通知を受け取っていないときに出す。「今はしない」でこの端末では出さない。クラスは `notify-prompt`・`notify-prompt-text`・`primary small`・`ghost small`・`error small`） |
| `LocalPrefs(service)` | この端末だけの設定（localStorage。`get(key, default)`・`set(key, value)`） |
| `ThemeSwitch(prefs, options)` | 画面の色（`current`・`apply()`・`set(v)`・`options`。html の `data-theme` を付け外しする） |
| `Dates` | `dateTime(t)`（2026/11/15 09:30）・`ago(t)`（「3分前」。7 日を超えたら日付） |
| `ApiBase` | `object Api extends ApiBase` の共通部分（get・post・put・patch・delete・`deleteWith`（本文つき）・`postRaw`・`putRaw`（画像などをそのまま）・`postFile`（multipart の file）・query・seg）。401 はログインへ |
| `Toasts`・`parts.ToastHost` | お知らせ（`show(text, link, error, action, ms)`・`withAction(text, label)(f)`・`error`・`report`）。`duration`・`errorDuration`・`max` を起動時に変えられる。ボタンのクラスは `act` |
| `Badge` | 未読の数を画面の外に出す（`set(n)`）。タブの題名の頭に「(n) 」、タブのアイコンの右上に赤い丸と数（別のオリジンのロゴで CORS を許していなければ付けない）、インストールした Web アプリのアイコンに数（Badging API）。`AppNames.relogo` でロゴに替えても印を描き直す。画面を閉じている間は `sw.js` がプッシュ通知を受けたときにアプリのアイコンに印を付ける（ペイロードの `badge` が数ならその数） |
| `Dialog`・`parts.DialogHost` | 確認・入力・選択（`confirm`・`prompt(danger, placeholder)`・`choose(radio, onCancel)`・`alert`） |
| `LeaveGuard.install(dirty)` | 保存していない変更があるときに、画面を移る・閉じる前に確かめる |
| `SaveBar.install()` | 保存の帯（`<div class="savebar">`）を画面の下に浮かべ、入力すると「未保存の変更があります」と出す。⌘S・Ctrl+S で、保存の帯か、ダイアログの保存のボタン列（`save-actions`）を持つフォームを送る。スタイルも入れる（起動のときに 1 回呼ぶ） |
| `ScreenCapture.pick(Prefs, 映像の条件)(f)`・`watchFrames` | 画面共有で取り込む画面を選んでもらう。Mac では、この端末で初めて使う前に OS の許可を説明する。許可が無い・音を取り込めないときは直し方とやり直すボタンを出し、始まっても映像が届かない・真っ暗なら本人に知らせる |
| `Platform.mac`・`apple` | パソコンの Mac か・Apple の端末か（キーの表記に使う） |
| `parts.Avatar`・`parts.Combo`・`Person`・`Opt` | 人のアイコン、オートコンプリート（`onQuery`・`filter = false` でサーバーの検索にも使える） |
| `parts.UserPicker`・`PeopleSearch` | 人を探して選ぶ（`search: String => Future[List[Person]]`。`PeopleSearch` を使うと、選んだ Person から元の値を引ける。`combo` で Combo の見た目） |
| `parts.EmojiPicker`・`CustomEmojis`・`EmojiSearch` | リアクションの絵文字（分類は `categories` で渡す）とカスタム絵文字（/api/emoji）。上の欄で、日本語・英語の名前で探せる（名前は Unicode CLDR の注釈。`EmojiNameData` は `tools/emoji-names.mjs` で作る） |
| `parts.ApiTokenSettings`・`ApiTokens` | API トークンの作成・失効と MCP のつなぎ方（/api/tokens。文言は props） |
| `Rich.directive(lowlight, languages)` | v-html の後処理（コードブロックの色付け・連携したサービスのリンクの名前。`LinkTitles.start` で動かす） |
| `Dom`・`Images`・`Formats` | DOM のイベント・コピー・ダウンロード・ファイル、アイコンの切り抜き、頭文字・バイト数 |

### OAuth の提供側（`sbirds.oauth`）

`build.sbt` に `lazy val libOauth = ProjectRef(sbirdsLib, "oauth")` を足し、`api`（ストアを `db` に置くなら `db` も）の `dependsOn` に加えます。

`OAuthProvider` は `/oauth/authorize`（GET・POST）・`/oauth/token`・`/oauth/revoke`・`/oauth/whoami` を持ちます。次のことは lib が決めていて、サービスからは変えられません:
許可は画面のログイン（Cookie のセッション）だけ、redirect_uri は完全一致、PKCE（S256）は必須、コードは 1 回限り、クライアントの秘密は定数時間で比べる、
フォームとして読めない本文は 500 にせずエラーの画面（トークン・失効では `invalid_request`）、
トークン・失効のフォームの空の値は「無い」として扱う（`grant_type` が空なら `invalid_request`）、ログインへの 302・redirect_uri への 302・失効の応答は `no-store`、
invalid_scope の `error_description`（`OAuthProvider.InvalidScopeDescription`）と grant_type が無いときの文言（`OAuthProvider.GrantTypeMissing`）、
`login_hint`（連携元の利用者の sub）と今の利用者の sub が違えば許可させない・許可の画面にどのアカウントとして許可するかを出す・トークンの応答に `sub` を足す。
サービスごとの違いは `OAuthProvider.Host[S]`（S は画面のセッションの型）と `OAuthProvider.Settings` で差し込みます。

```scala
import sbirds.oauth.{OAuthClient, OAuthCode, OAuthKeyStore, OAuthProvider}

// 設定: OAUTH_CLIENTS（無ければ空）. redirectUri は https:// か、手元のホスト（localhost・127.0.0.1・[::1]・*.localhost）の http://
clients <- OAuthClient.fromEnv()
clients <- OAuthClient.fromEnv(OAuthClient.Rules(                       // 知らないスコープ・id の重なりをエラーにするサービス
  scopes = List("read", "write", "send"),
  scopeError = Some(id => s"OAUTH_CLIENTS の $id の scopes は read・write・send から選んでください"),
  duplicateError = Some("OAUTH_CLIENTS の id が重なっています")))

// 保存: oauth_code と api_key（text[] の scopes・oauth_client）の形なら OAuthKeyStore だけでよい（表のマイグレーションは各サービス）
val oauth = new OAuthKeyStore(xa, revokeOnReuse = true)                 // 使用済みのコードが再び出されたら、そのコードで発行したキーを失効させる
// 発行先の表が違うサービスは、認可コードだけ lib に任せる（onReuse は同じトランザクションで動く ConnectionIO）
final class OAuthStore(xa: Transactor[IO]) extends sbirds.oauth.OAuthCodeStore(xa, hash => sql"…".update.run.void) { … grant・refresh … }

final class OAuthRoutes(oauth: OAuthKeyStore, activity: ActivityStore, sessions: SessionAuth, cfg: ApiConfig) {
  private val host = new OAuthProvider.Host[AuthSession] {
    val settings = OAuthProvider.Settings("stui", cfg.cookieSecure)     // 名前は Cookie（__Host-stui_oauth_csrf）・realm・画面の題に使う
    val codes = oauth
    def client(id: String) = IO.pure(cfg.oauthClients.find(_.id == id))
    def browserSession(req: Request[IO]) = sessions.fromRequest(req).map(_.filter(_.isSession))   // API キーの Bearer は None にする
    def userId(s: AuthSession) = s.user.id
    def account(uid: UUID) = oauth.account(uid)                         // 表示名と IdP の sub（app_user の形でなければ AccountSql を渡す）
    def tokenOwner(req: Request[IO], c: OAuthClient, token: String) = oauth.keyOwner(Crypto.sha256(token), c.id)
    def consent(req: Request[IO], c: OAuthClient, s: AuthSession, scopes: List[String]) =        // フォームの手前までの本文
      IO.pure(OAuthProvider.Consent(s"${c.name} との連携", s"<h1>…</h1><ul class=\"muted\">…</ul>"))
    override def authorized(req: Request[IO], s: AuthSession, c: OAuthClient, scopes: List[String]) =
      activity.audit(Some(s.user.id), "web", "oauth.authorize", Some(c.id), Json.obj())
    def issue(req: Request[IO], c: OAuthClient, oc: OAuthCode) = {       // 認可コードを確かめた後に呼ばれる
      val (key, prefix) = ApiKeys.generate()
      oauth.replaceKey(oc.userId, c.id, s"${c.name} 連携", prefix, Crypto.sha256(key), oc.scope.split(' ').toList)
        .as(OAuthProvider.Token(key, oc.scope))                         // refresh のあるサービスは expiresIn・refreshToken も
    }
    def revoke(req: Request[IO], c: OAuthClient, token: String) = oauth.revokeKey(Crypto.sha256(token), c.id)
  }
  val routes: HttpRoutes[IO] = new OAuthProvider(host).routes           // サービス固有のパスは <+> HttpRoutes.of[IO] { … } で足す
}
```

`Host` で差し替えられるもの（どれも既定がある）:

| メンバー | 既定 | 差し替えるサービスの例 |
|---|---|---|
| `scopes(c, requested)` | 空白区切り・省くと read・クライアントに許したものだけ（`OAuthProvider.requestedScopes`） | 並べ直す（skereru）・集合で扱う（skotare） |
| `codeScope(c, scopes)` | 空白区切り | トークンのスコープが 1 つの値（read / write）のサービス（skaka・skuaka・skotare） |
| `page(title, body, status)` | sbirds 共通の枠（`Settings.accent`・`extraCss` で色と CSS を足せる） | ロゴの画像・CSP が違う（skaka・skereru・skiwi）. `OAuthProvider.htmlResponse` で応答にする |
| `refresh` | None（`refresh_token` は unsupported_grant_type） | skereru・skuaka・skotare: `Some((req, c, refreshToken, form) => IO[Either[Failure, Token]])` |
| `secretMatches(c, secret)` | 平文を定数時間で比べる | 秘密をハッシュで持つ（skiwi） |
| `decisionSession(req)` | `browserSession` が無ければ「ログインが切れました…」 | 文言を分ける（skiwi） |
| `limit(req)` | 本文を 64KB まで（`OAuthProvider.MaxFormBytes`） | 上限を変える（skawau） |
| `authorized(…)` | 何もしない | 監査の記録 |

`Settings` のそのほかの項目: `csrf`（Some なら許可・拒否の POST で `Csrf.fromOwnScreen` も確かめる。全体に `Csrf.routes` を掛けていないサービス向け）、
`unreadableForm`・`loginExpired`・`csrfExpired`（エラーの画面の文言）、`loginPath`、`codeTtlSeconds`。

### Routes の共通部分・セッション・ログイン（`sbirds.http`）

各サービスの `RouteSupport`・`SessionAuth`・`AuthRoutes` に共通していた部分です。主体の型（AuthSession・Principal）と認証（`authed` など）は各サービスに残します。

```scala
// RouteSupport: body・param・intParam・UuidVar・redirect は RouteHelpers のものを使う
trait RouteSupport extends sbirds.http.RouteHelpers {
  protected def sessions: SessionAuth
  protected def bodyInvalid: sbirds.shared.ErrorCode = ErrorCode.RequestBodyInvalid   // 本文の読み取り中の AppError（BodyLimit の「大きすぎる」）はそのコードの応答
  …err・authed・sessionOnly などはサービスごと…
}

// SessionAuth: Cookie の組み立て・発行・取り消し・表示名
private val cookie = new SessionCookie(cfg.cookieName, cfg.cookieSecure, cfg.sessionTtl)
def fromRequest(req: Request[IO]) = HttpParts.bearer(req).filter(ApiKeys.looksLike) match {
  case Some(key) => …
  case None => cookie.hash(req) match { case Some(h) => users.findSession(h, Instant.now())…; case None => IO.pure(None) }
}
def issue(user: User, claims: Option[String] = None) = cookie.issue((hash, expires) => users.createSession(hash, user.id, expires, claims))  // claims は LoginResult.sessionClaims
def appNames(req: Request[IO]) = cookie.appNames(req)(users.sessionClaims)
def revoke(req: Request[IO]) = cookie.revoke(req)(users.deleteSession)   // deleteSession: Array[Byte] => IO[Unit]

// AuthRoutes: login・callback・logout
private def getAuthLogin(req: Request[IO]) = OidcLoginFlow.login(flow)(req)
private def getAuthCallback(req: Request[IO]) = OidcLoginFlow.callback(flow)(req)
private val flow = new OidcLoginFlow.Host[LoginResult] {
  val idp = oidc.map(OidcLoginFlow.Idp(_))                               // 自前の OIDC クライアントは Idp[R] を実装して渡す
  val cookie = OidcLoginFlow.StateCookie("skotare_login", cfg.cookieSecure, maxAge = 600)
  override def idpErrorParam = true                                      // IdP の error パラメータを見るサービス
  def returnTo(req: Request[IO]) = SafePath.of(param(req, "returnTo"))
  def saveState(state: String, verifier: String, nonce: String, back: String) = users.saveLoginState(state, verifier, nonce, back)
  def takeState(state: String) = users.takeLoginState(state)
  def redirect(to: String) = AuthRoutes.this.redirect(to)
  def withoutIdp(req: Request[IO], back: String) = if cfg.devLogin then redirect(s"/login?returnTo=…") else err(ErrorCode.OidcNotConfigured)
  def failed(req: Request[IO], f: OidcLoginFlow.Failure) = f match {     // 理由ごとの応答（エラーコード・画面）はサービスごと
    case Failure.Denied(e) => err(ErrorCode.LoginDenied, e.getMessage)   // LoginDenied の文言だけは利用者に見せてよい
    case Failure.Failed(e) => Errors.respondLogged(ErrorCode.LoginFailed, String.valueOf(e.getMessage), Some(req), Some(e))  // 詳細はログにだけ
    case …
  }
  def loggedIn(req: Request[IO], res: LoginResult, back: String) = …upsert → 無効の確認 → sessions.issue → redirect(back, Some(cookie))…
}
OidcLoginFlow.logoutRedirect(oidc, s"${cfg.publicUrl}/", fallback = "/")   // IdP の end_session の URL（client_id で知らせる. なければ fallback）
```

`StateCookie` の引数でサービスごとの今の値を渡します: `maxAge`（600 か 900）、`path`（既定 `/auth`）。
Cookie には state の SHA-256 を入れ、callback では code が無くても先に Cookie と照合し、照合できた後は結果によらず Cookie を消します（変えられない）。
`Errors.respondLogged(code, logDetail, req, cause)` は、詳細をログにだけ出して、利用者には code の既定の文言を返します。

### 秘密の値を DB に暗号化して持つ（`SecretBox`・`SecretRewrap`）

- 作る: `new SecretBox(cfg.appSecret, "<サービス>-secret-box:", SecretBox.previous(sys.env.get("APP_SECRET_PREVIOUS")))`。
  APP_SECRET は設定の読み取りで `SecretBox.checkSecret` を通す（32 文字未満は起動しない）。salt は変えない。
- 書く・読む: `box.encrypt(値, SecretBox.context("webhook", "secret_enc", id))`・`box.decrypt(enc, 同じ文脈)`。
  文脈は AAD になるので、別の行・列に写した暗号文は開けない。行の鍵は、あとから変わらない値（主キー）にする。
- 書き直す: 起動のときに裏で `SecretRewrap.run(xa, lock, box)(columns, plains)`。JobLock で 1 台だけが動かす。
  - `columns`: 暗号文の列（`SecretRewrap.Column("webhook", "secret_enc")`・`SecretRewrap.IntegrationToken`）。前の形式（v1・接頭辞なし）と
    前の鍵の値を今の鍵の v2 に書き直す。空の文字列は飛ばす。bytea の列は `bytes = true`（v2 は文字列を UTF-8 で入れる）。
  - `plains`: 前の版の平文の列（`SecretRewrap.Plain("share", "token", "token_enc", hash = Some("token_hash"), where = Some("kind = 'link'"))`）。
    暗号文の列（とハッシュの列）に移して、平文の列を null にする。移した暗号文の列も書き直しの対象になる。
  - 開けない値は残して SBL-9601 で出す。JSON の中にある暗号文などは、サービスの側で書き直す（`box.needsRewrite`・`box.rewrite`）。
- 移している間の読み方: `box.reveal(暗号文の列, 平文の列, 文脈)`（暗号文が無ければ平文の値）。
- URL が鍵の URL を返すとき: `SecretBox.maskUrl(url)` で伏せ、編集で送られてきた値は `SecretBox.unmaskUrl(送られた値, 今の値)` で戻す。
- APP_SECRET を入れ替える: 新しい値を APP_SECRET に、前の値を APP_SECRET_PREVIOUS に入れて全ノードを起動し直す。
  書き直しが済んだら（ログの `[secret-rewrap]`）、APP_SECRET_PREVIOUS を外す。
- 値で引く秘密（公開リンクなど）は、引くための `SecretBox.hash(値)` と、表示し直すための暗号文を持つ。

### IdP で使えなくなった利用者を止める（サービスの組み込み方）

sruru で無効にした・アクセスを許すグループから外した・同意を取り消した・削除した人を、各サービスでも自動で止め、sruru で戻したら自動で戻します。
知らせ（push）と、取りこぼしの保険の 1 日 1 回の照らし合わせの 2 つで届きます。サービスが書くのは「止める」「戻す」の 2 つの処理だけで、
その SQL も `IdpRevokeSql` にあるので、サービスに残るのはサービス固有の後始末（接続を切る・監査ログなど）だけです。

| 部品 | 置き場所 | 役目 |
|---|---|---|
| `UserEvents`・`UserEvent` | `auth`（`sbirds.auth`） | `user_update_token` の JWT を確かめて `Updated(sub, claims)` か `Revoked(sub, reason)` にする（typ・iss・aud・exp・events・reason・署名） |
| `UserEventHandler` | `auth`（`sbirds.auth`） | サービスが実装する: `revoked(sub, reason)`・`restored(sub)`・`updated(sub, claims)`（既定は何もしない） |
| `IdpDirectory.status`・`IdpStatus` | `auth`（`sbirds.auth`） | `POST {issuer}/api/directory/status` で `Active`・`Revoked(reason)`・`Unknown` を問い合わせる。失敗は Left（空と混ぜない） |
| `IdpRevokeSql` | `db`（`sbirds.db`） | 止める（`revoke`）・戻す（`restore`）・照らし合わせる sub の一覧（`subs`）の SQL。`ConnectionIO` を返す |
| `UserEventRoutes` | `http`（`sbirds.http`） | `POST /auth/user-events` の受け口。成功 204・本文の誤り 400・確かめの失敗 401・handler の失敗 500。`optional` は OIDC があるときだけつなぐ |
| `UserReconciler` | `http`（`sbirds.http`） | 500 件ずつ問い合わせ、revoked は `revoked`、active は `restored` を呼ぶ。失敗した回は何もしない。`job_lock` で全ノードを通して 1 日 1 回。`optional` は OIDC があるときだけ動かす |
| `FakeIdp` | `devidp`（`sbirds.devidp`） | テスト用の偽の IdP。発見の文書・JWKS の `HttpApp`、`oidc`、知らせの JWT（`revoked`・`updated`。`forged = true` で署名の合わない偽物）、`post` |

理由（`reason`）は `disabled`・`access_removed`・`consent_revoked`・`deleted` のどれか（`UserEvents.Reasons`）です。
`/auth/user-events` は Cookie を使わず署名付きの JWT だけで確かめるので、CSRF の確認の対象外です（sruru からの要求には Cookie が付かないので、`Csrf` を全体に掛けていても通ります）。

1. マイグレーション（管理者が手で止める `disabled` とは別の列にする）:

   ```sql
   alter table app_user add column idp_revoked_at timestamptz, add column idp_revoked_reason text;
   ```

2. Store（`IdpRevokeSql` に表と列の名前を渡す。既定は `app_user`・`id`（uuid）・`sub`・`session`・`user_id`・`idp_revoked_at`・`idp_revoked_reason`）:

   ```scala
   private val idp = IdpRevokeSql()   // 例: IdpRevokeSql(users = "users", sessions = "sessions", touch = Some("updated_at"), skip = Some("service"))

   // 止める: 印を付け（付いていれば時刻はそのまま）、画面のセッションを消す. Some(Revoked(id, newly)) を返す（newly: 今回はじめて止めた）
   def idpRevoke(sub: String, reason: String): IO[Unit] = tx(idp.revoke(sub, reason)).void
   // 戻す: IdP で止めた印だけを外す（管理者が手で付けた disabled は変えない）. 印を外した人の ID を返す
   def idpRestore(sub: String): IO[Unit] = tx(idp.restore(sub)).void
   // 照らし合わせる sub（止めた人も含める. 既定は dev: で始まる sub を除く. 除く頭・条件を足せる）
   def oidcSubs: IO[List[String]] = tx(idp.subs(List(IdpRevokeSql.DevPrefix, "agent:"), Some(fr"not is_bot")))
   ```

   - `touch` は止める・戻すときに `now()` を入れる列（`updated_at` など）、`skip` は真なら止めず照らし合わせにも入れない boolean の列（サービスの利用者など）。
   - 名前は `Fragment.const` でそのまま SQL に埋めるので、コードに書いた定数だけを渡します（識別子の形でなければ作るときに失敗します）。
   - あわせて、画面のセッション・API トークン・連携のトークンを確かめる所すべてで、`idp_revoked_at` があれば `disabled` と同じく断ります。
     OIDC のログインに成功したら `idp_revoked_at` を空にします（sruru が使ってよいと判断したため）。

3. handler（知らせの送り直しと、毎日の照らし合わせで何度も呼ばれるので、何度呼ばれても同じ結果にする。知らない sub は何もしない）:

   ```scala
   final class IdpUserEvents(users: UserStore) extends sbirds.auth.UserEventHandler {
     def revoked(sub: String, reason: String): IO[Unit] = users.idpRevoke(sub, reason)   // ＋接続を切る・監査ログなど
     def restored(sub: String): IO[Unit] = users.idpRestore(sub)
     // 名前・メールアドレスも更新するなら: override def updated(sub: String, claims: Json): IO[Unit] = …
   }
   ```

4. Main でつなぐ（受け口はログインを求める認証より前に。照らし合わせは `loops` などで `background` に。`lock` は今の `new JobLock(xa, cfg.nodeId)`）:

   ```scala
   val idpEvents = new IdpUserEvents(users)
   // 受け口: oidc は Option[OidcClient]（OIDC を使わないときは何もつながない）
   val userEvents = UserEventRoutes.optional(oidc, idpEvents)
   // 1 日 1 回の照らし合わせ（OIDC を使わないときはすぐ終わる. 問い合わせ先は oidc の設定から作る）
   val reconcile: IO[Unit] = UserReconciler.optional(oidc, http, lock, idpEvents)(users.oidcSubs)
   ```

   `UserReconciler.daily` は 1 時間ごとに `job_lock` の `idp-reconcile` を確かめ、空いていたノードだけが動かします（23 時間空ける）。
   間隔などを変えるときは `new UserReconciler(directory, subs, handler).daily(lock, every = …, check = …)`。1 回だけ動かすときは `runOnce`。

5. テスト（build.sbt の api に `libDevidp % Test` を足す。`lazy val libDevidp = ProjectRef(sbirdsLib, "devidp")`）:

   ```scala
   for {
     oidc <- FakeIdp.oidc
     app = UserEventRoutes(oidc, idpEvents).orNotFound
     fake <- app.run(FakeIdp.post(FakeIdp.revoked(sub, forged = true)))   // 401
     ok <- app.run(FakeIdp.post(FakeIdp.revoked(sub, "deleted")))          // 204
     back <- app.run(FakeIdp.post(FakeIdp.updated(sub)))                   // 204
   } yield ()
   ```

6. sruru に、そのサービスのクライアントの `user_update_uri` として `https://<サービス>/auth/user-events` を登録します（構築の `apps.yml` の sruru の登録）。

ログに出るコード: 本文の誤り `SBL-1006`（400）・確かめの失敗 `SBL-1007`（401）・handler の失敗や IdP の鍵を取れない `SBL-9401`（500。sruru が送り直す）、
照らし合わせの問い合わせの失敗 `SBL-9402`（その回は何もしない）・1 人分の handler の失敗 `SBL-9403`（ほかの人は続ける）。

### JWS の署名と検証（`Jose`・`JwsAlg`）

- 方式は `JwsAlg` の一覧から選ぶ。相手が新しい方式（量子耐性のある ML-DSA など）に対応したら、`JwsAlg` に足すだけで署名・検証・JWK の読み書きが通る。
- 署名: `Jose.sign(JwsAlg.MlDsa65, kid, privateKey, claims, typ = "JWT")`。鍵は `Jose.generate(alg)`、保存は `Jose.encodePrivate`・`decodePrivate(alg, s)`。
- JWKS: `Jose.publicJwk(kid, alg, publicKey)`（`alg` を必ず入れる）。読むのは `Jose.publicKey(jwk)`。
- 検証: `Jose.verify(jwt, jwks, allowed)`（中身の JSON を返す）。鍵は kty・alg・kid が合うものだけを使う。登録した証明書の鍵で確かめるなら `Jose.verifyWith(jwt, publicKey)`。
- ML-DSA-65 の JWT は 5 KB ほど（署名 3309 B）。URL に入れない（`OidcClient.logoutUri` は自動で外す）。

## エラーコード

各サービスは `ErrorCode.scala` の1ファイルに `enum ErrorCode(code, status, message) extends sbirds.shared.ErrorCode` でまとめます。
`Errors.respond` / `Log.report` を通すと、`[SKEA-2005] 404 タスクが見つかりません` の形でログに出ます。lib 自身のコードは `SBL-xxxx` です。

## アプリの表示名

sruru に登録したアプリケーションの名前（グループごとの上書きを反映したもの）を、ID トークンの `sbirds_apps`・`sbirds_app` で受け取ります。
バックエンドは `sbirds.auth.AppNames.fromIdToken`、画面は `sbirds.web.AppNames`（`self`・`of("stui")`）で使います。

## 共通スクリプトと道具

- `scripts/`: 各サービスの `scripts/` に配る共通スクリプト（`lib.sh`・`dev-restart.sh`・`dist.sh`）。プロジェクトごとの設定は各サービスの `scripts/dev-env.sh` に書く。
  - `dist.sh`: 配布物（`dist/lib/*.jar`・`dist/static`）を作る。jar の manifest の版は「観測のリソース」の節のとおり。
  - `dev-restart.sh`（`lib.sh` の `run_sbt`）: sbt を裏で起動し、ログに準備完了の文言が出るまで待つ。失敗と見なすのは、sbt が終わったときと、
    sbt の失敗の行（`[error] (…) Compilation failed`・`[error] Total time`・`Nonzero exit code`）が出たときだけ
    （アプリの標準エラー出力の「`[error] WARNING: …`」などの警告では戻らない）。
  - 複数台の構成の試験（`lib.sh` の `ha_*`）: 各サービスの `docker-compose.ha.yml`（アプリのノードは `app1`… か `node-a`…、入口は `haproxy` か `lb`、
    Patroni の DB は `pg1`…）を、`scripts/ha-up.sh`（`ha_up`. 配布物とイメージを作って起動する）で立ち上げる。
    `scripts/ha-test.sh` は `ha_create`・`ha_read`・`ha_count`（と任意の `ha_prepare`・`ha_extra`）を定義して `ha_check` を呼ぶ。
    `ha_check` は、全ノードへの作成と読み出し → ノードを 1 台止めて続けられるか → Patroni があればプライマリを止めて切り替わるか → 件数、を確かめる。
    `ha_api` は Origin と画面の専用のヘッダー（`X-<サービス>`）を付けるので、CSRF の確認を通る。
    sbirds-deploy の `plan.py check` は、`ha: true` の宣言と `scripts/ha-up.sh` の有無が合っているかを確かめる。
  - シェルの変数の直後に全角の文字を続けるときは `${var}` と書く（`$var（` はロケールによって変数名の一部として読まれる）。
  直したら `tools/sbirds sync-scripts` で配り、`tools/sbirds check-scripts` で揃っているか確かめる。
- `templates/`: 同じ仕組みで配る、スクリプト以外の共通ファイル（`logback.xml`・`frontend/public/sw.js`・`frontend/vite-scalajs.js`・
  `scripts/ha-up.sh`・`deploy/docker/haproxy.cfg`（複数台の構成の試験の入口））。配る先のファイルがすでにあるリポジトリにだけ配る。
  配る先・サービスごとに残す行（sw.js の `const SKIP = `・`const CACHE = `）・配らないリポジトリ（logback.xml は skorimako、haproxy.cfg は独自の設定を持つ skorimako・skereru・stiti・skotare・skakapo）は `tools/sbirds` の `SHARED_FILES` に書く。
  ひな形の中の `@SERVICE@` はリポジトリの名前に置き換わる。
- `tools/sbirds`: sbirds の全リポジトリをまとめて扱う道具（`status`・`pull`・`test`・`fmt-check`・`lib-bump` など。`tools/sbirds help` で一覧）。
- `tools/emoji-names.mjs`: 絵文字の名前の表（`EmojiNameData.scala`）を、Unicode CLDR の注釈（npm の `cldr-annotations-full`・`cldr-annotations-derived-full`）から作り直す。使い方はファイルの先頭。
