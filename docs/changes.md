# 版ごとの変更点

参照を上げるサービスが気にすること。

## v0.5.64（sruru で変えた名前・画像を写す SQL）

- `IdpRevokeSql.update(sub, profile)`: 変更の知らせ（`UserEventHandler.updated`）で、名前・メールアドレス・画像を写す SQL. サービスは
  `users.updateFromIdp(sub, IdpProfile.of(claims))` → `tx(idp.update(sub, p)).void` だけを書く. `IdpAvatar.Copied` を使うサービスは
  `copied = true`、確かめ済みのメールアドレスだけを使うサービスは `trustedEmail` を渡す.
- `sbirds.testkit.IdpUpdatedCheck`: サービスの `IdpUserEvents` が知らせのとおりに値を変えるかの確かめ.
- `db` が `auth` に依存する（`IdpProfile` を受け取るため）.

## v0.5.63（sruru で変えた名前・画像を、ログインを待たずに合わせる. 引用の枠の属性）

- `sbirds.auth.IdpProfile.of(claims)`: クレームから名前・メールアドレス・画像などを読む. ログイン（`IdToken`）と同じ読み方なので、
  サービスの `UserEventHandler.updated`（変更の知らせ）で使い、利用者の行に写す（手本は stui の `IdpUserEvents`・`UserStore.updateFromIdp`）.
- `IdpAvatar.Copied`: 連携を有効にしたとき、`idp_avatar_url` がまだ無い人は保存したアイコンのままにする（これまでは頭文字になっていた）.
- `RichDoc.blockquoteAttrs`: 引用の枠に、サービスごとの属性を足せる（stui が、引用した元のメッセージの ID を付ける）.
- `IdpAvatar.Copied.setPicture`: IdP の picture を入れる set の項目. ログインの upsert と、変更の知らせの update で使う.

## v0.5.62（本文の文字の色と、リンクのボタン）

- 本文の文字の色: 色は、文字のノードの `color`（色の名前。セルの背景と同じ 9 色）に保存し、`RichDoc` が `<span data-fg="…">` にする。
  マークにはしない（古い版の画面が、知らないマークのある本文を空で開いてしまうため。古い版で編集すると、色だけが落ちる）。
  色の値は `editor-base.css` の `--fg-<色>`（ライト・ダーク）。
- `sbirds.web.TextColors`: エディタのツールバーに置く「文字の色」のボタンと、色の一覧。サービスの `Editor.scala` は、自前の `cellColors` を
  `TextColors.colors` に替え、`TextColors.Button` を置いて、ツールバーの更新のときに `refresh()` を呼ぶ。
- エディタの 🔗: 文字を選んでいなければ、URL をそのまま文字にして入れる（これまでは何も入らなかった）。
- `Combo`: 長い候補は「…」で切り、画面の右にはみ出さない。
- `templates/editor-base.{js,css}` を直したので、`tools/sbirds sync-scripts` で配る。

## v0.5.61（「3分前」の表示と、その個人設定）

- `sbirds.web.Times`: 投稿などの日時の表示。1 時間以内は「たった今」「3分前」（既定はオン）、それより前は選んだ形式で書く。
  `Dates.ago`・`Dates.at`（新しい）はこれを使う。`.st` の `{{ }}` の中で呼べば、時間がたつと書き直される。
- `parts/TimeSettings.st`: 設定の部品（この端末に記憶する）。設定の画面に置く。
- サービスの Fmt は `export sbirds.web.Dates.{ago, at, dateTime}`（ISO の文字列なら `IsoDates`）。投稿・コメント・更新の日時は `at`、
  期限・予定・監査ログは `dateTime` のまま。`at` を使う所には `title` に `dateTime` を付ける。
- `sbirds.shared.TimeFormat`: stui から移した日時の形式。`IsoDates` の日付の区切りは `/` になり、`ago` が日付に変わるのは 7 日から（`Dates` と同じ）。

## v0.5.60（塗りつぶしたボタンの字の色）

- ダイアログの消すボタンと、絵文字の一覧の消す印の字は、変数 `--on-accent`（無ければ白）で塗る。
  `style.css` で、ライトは白、ダーク（`--accent`・`--danger` が明るい色）は `#0b1220` にしておく。

## v0.5.59（拡大した画像のダウンロード）

- `ImageZoom`: 拡大した画像の上に、ファイルの名前と「ダウンロード」「閉じる」を出す。ほかのサイトの画像は、保存の代わりに新しいタブで開く。

## v0.5.58（連携の確認の画面の配色）

- 連携の確認の画面（`OAuthProvider`）と、エディタのコードの言語名の色: 灰色の字を読みやすくし、ダークの地を暗くした（各サービスの `style.css` の配色に合わせた）。

## v0.5.57（画面への知らせ・本文・利用者・ログインなどの共通の部品）

- `sbirds.db.FeedLoop`・`sbirds.http.FeedHub`・`sbirds.http.Sse`・`sbirds.web.LiveStream`: 画面への知らせ（SSE）の共通の部品（README の「画面への知らせ」）。
- `NetGuard.socketFactory(ip, opened = …)`: 作ったソケットを受け取れる（時間を超えた処理を、外から接続を閉じて止めるため）。
- `MarkdownParse`: 改行以外の行の区切り（CR・NEL・LS・PS）も改行として読む。表は 100 列・2 万セルまで（超えた行は段落になる）。
- `McpContent`: 1 億画素を超える画像は、縮めて返さない（展開でメモリを使い切らないように、寸法を先に確かめる）。
- `GoogleLink`: 保存したトークンを消すのは、Google が `invalid_grant` を返したときだけ（一時的な失敗では残す）。
- Scalactive 0.7.6。サービスの `project/plugins.sbt` もそろえる。
- **消したもの**: `sbirds.web.Dom.value`・`checked`・`composing`。Scalactive の `event.value`・`event.checked`・`event.composing` と、
  変換中のキーを無視する修飾子 `@keydown.noime`（`@keydown.enter` などのキーの修飾子は、もともと変換中には動かない）を使う。
- `sbirds.shared.RichDoc`: 本文（Tiptap の JSON）を HTML・Markdown・平文にする共通の部品。サービスは `object RichText extends RichDoc` にし、
  独自の行内の部品（`atoms`）・まとめてのメンションの宛先（`groupRoles`）・上限（`maxDepth`・`maxNodes`）だけを書く。
- `sbirds.db` の `UserAdmin`・`UserGroups`・`ApiKeys`・`ApiTokenRows`・`SavedAvatar`・`KeyedAvatar`: 各サービスの UserStore で同じだった SQL。
  `SessionTxStore` に混ぜて使う（表の名前と列は `UserParts.scala` の先頭）。形の違うところは `override` する。
- `sbirds.shared.ApiTokenDto`: 個人の API トークン（一覧・発行の応答）。
- `sbirds.http.RecentEmojiEndpoints`: `/api/me/recent-emojis`。サービスは `signedIn` だけを書く。
- 画面: `parts.LoginCard`（開発用のログイン）・`parts.ApiKeys`（API キーの発行・失効）・`parts.OnceBox`（一度だけ見せる値）・
  `parts.AuditTable`（監査ログの表. 行は `AuditRow`）・`SideNav.follow()`（横に並んだメニューで、開いている項目を見える位置に出す）・
  `Dom.stop`・`selectAll`・`hasFiles`。
- `templates/`: 本文のエディタの共通の土台（`editor-base.js`・`editor-base.css`・`lowlight.js`・`langs.js`）。`tools/sbirds sync-scripts` で配る。

## v0.5.55（アプリの切り替えの一覧を画面に収める）

- `parts/AppSwitcher.st`: 一覧が画面からはみ出す分を、横にずらす（狭ければ幅も縮める）。ボタンが画面の左のほうにあるときは `:left="true"` にする。
- `sbirds.web.Dom.keepInside(el)`: 開いた一覧などを画面の内側に収める（`parts/EmojiPicker.st` から移した）。

## v0.5.54（MCP のツールで大きなファイルを上げる）

- `sbirds.mcp.McpUploads`: ファイルを上げるツールの共通の部品。渡し方は 2 つ。
  - `data` に base64（小さなファイル。中身が AI の文脈を通るので、数十 KB まで）。
  - `data` を省くと、期限付き（15 分）の券と curl を返す。AI がそれを実行して `PUT /mcp/uploads` に送る（中身は文脈を通らない）。
  - 券（`X-Upload-Ticket`）は、送り先・ファイル名・期限・呼び出し元の Authorization を `SecretBox` で暗号化したもの。サーバーに状態を持たない。
    権限は、受けたときに REST の側でもう一度確かめる。期限の間は同じ送り先に何度でも使える。
  - 組み込み: `McpServer.routes(host) <+> uploads.routes`。全体の本文の上限（`BodyLimit`）では、`/mcp` に `McpCaller.MaxBodyBytesWithFiles`、
    `/mcp/uploads` にファイルの上限を許す。前段のリバースプロキシの本文の上限にも注意する。
- `McpCaller.uploadStream`・`putStream`: 中身をメモリに溜めずに、内部の REST に送る。

## v0.5.40（絵文字 1 つの判定）

- `sbirds.shared.Emoji.isOne`: 絵文字 1 つか（肌の色・ZWJ でつないだもの・旗・キーキャップを含む. 文字を混ぜたもの・2 つ並べたものは断る）。
- `sbirds.shared.TextFold`: 表記ブレを吸収した比べ方（全角・半角（NFKC）、英字の大小、カタカナ・ひらがな）。`TextFold.contains(text, q)` で候補を絞る。DB の側は `sbirds.db.Sql.folded`・`Sql.foldedLike`（同じ規則を SQL で行う）。`parts.Combo` の絞り込みもこれを使う。
- `sbirds.shared.MentionRank.sort`: メンションの候補の並べ替え（文脈で近い人〈担当・最近書いた人など〉を上に、打った文字で始まる名前を次に、自分をいちばん下に）。
- `sbirds.shared.RecentEmojiList`・`sbirds.web.RecentEmojis`・`sbirds.db.RecentEmojiStore`: 絵文字の選択画面の「最近」。利用者ごとにサーバー（`GET`・`POST /api/me/recent-emojis`. 各サービスの `RecentEmojiRoutes`）に覚え、端末をまたいで同じものを出す。端末の localStorage は写し。API の無いサービスでは端末の分だけを使う。
- 絵文字を選ぶ欄の検索は各サービスの分類にない絵文字（🙇 など）も出すので、リアクションの受け付けはこれで確かめる（stui から移した）。

## v0.5.39（絵文字の「最近」）

- `parts/EmojiPicker.st`: 先頭に「最近」のタブを足した。選んだ絵文字（カスタム絵文字は `:名前:`）を `RecentEmojis` が新しい順に 24 個まで覚え、
  使ったものがあれば開いたときに「最近」を出す（無ければ今までどおり 1 つ目の分類）。削除したカスタム絵文字は出さない。
  - 覚える所はその端末の localStorage で、鍵は `sbirds.recentEmojis.<Observe.setUser の ID>`（人ごと. origin が違うのでサービスごとにも分かれる）。
  - `Observe.userId` を足した。`Observe.setUser` を呼んでいないサービスでは、端末に 1 つの扱いになる。

## v0.5.38（Markdown の読み取りの共通化・MCP のツールでファイルを受け取る）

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

## v0.5.37（通知を押したときの開き方・本文のカスタム絵文字）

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

## v0.5.36（MCP を sruru の OAuth で使う）

- `sbirds.auth.McpAccessTokens`・`McpGrant`: sruru が resource（RFC 8707）を指定されて出した MCP 用のアクセストークン（at+jwt）を確かめる
  （署名・iss・aud〈この MCP の URL〉・期限・スコープ「スラッグ:read/write」. HS 系・none は通さない）。
- `SessionAuthBase` に `mcpTokens`・`findOAuth` を足した（既定は None で、これまでと同じ）。渡すと、Bearer が JWT の形のときに確かめて
  `findOAuth` で持ち主を引く。MCP のツールが同じ Authorization で REST を呼ぶので、REST でも通る。
- `McpServer.Settings.oauth`（`OAuthResource`）: 渡すと `/.well-known/oauth-protected-resource`（と `…/mcp`）を出し、`/mcp` の 401 に
  `resource_metadata` を付ける（Claude のコネクタ・Claude Code が認可の入口を見つける）。渡さなければこれまでと同じ。
- 組み込み方と sruru の設定は `docs/mcp-oauth.md`。

## v0.5.35（数のない未読の印・プッシュ通知の数）

- `Badge.set(n, dot)`: `dot = true` で数が 0 のとき、数のない印を出す（題名に「(•) 」、タブのアイコンに小さな赤い丸、アプリのアイコンは `setAppBadge()`）。
  これまでの `Badge.set(n)` はそのまま使える。
- `PushMessage.badge`: アプリのアイコンに出す数（画面の Badge と同じ数え方で渡す. 0 なら消す. 省くと数のない印）。
  `templates/sw.js` は以前から `badge` を読む。

## v0.5.33（絵文字を選ぶ欄を内側に収める）

- `EmojiPicker`: 開いたとき、画面と、はみ出しを隠す親（スレッドの欄など）の内側に収める（狭ければ幅を縮め、横にずらす）。
  これまでは幅 320px のまま開き、狭い欄では切れていた。

## v0.5.32（エージェント専用アカウントの部品）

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

## v0.5.31（セッションの id_token の列を消す・チャットの本文などを lib にまとめる）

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

## v0.5.30（再認証・監査ログ・テストの土台を lib にまとめる）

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

## v0.5.29（各サービスの重複を lib にまとめる）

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

## v0.5.28（ID トークンを持たない）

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

## v0.5.27（移す前の挙動を保つための切り替えを消す）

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

## v0.5.26（JWS の方式の一覧と ML-DSA）

- `Jose`・`JwsAlg` を足した。JWS の署名・検証と JWK の読み書きを 1 か所にまとめ、方式は `JwsAlg` の一覧から選ぶ（RS256/384/512・ES256/384/512・EdDSA・ML-DSA-44/65/87）。
  - ML-DSA（FIPS 204. 量子耐性）は JOSE の下書き（draft-ietf-cose-dilithium）の形: alg `ML-DSA-65` など、JWK は `kty: AKP` と `pub`。
  - JWK に `alg` があれば header の alg と一致を必須にした。一覧に無い方式・none は断る。
- `Jws.verify` は公開鍵の方式を `Jose.verify` に任せる（HS* だけ自分で確かめる）。ML-DSA の id_token・知らせも確かめられる。
- `OidcClient.logoutUri`: 2048 文字を超える id_token（ML-DSA など）は `id_token_hint` に入れず、`client_id` だけで知らせる（v0.5.28 からは常に `client_id` だけ）。
- `DevIdp`・`FakeIdp` で方式を選べる（`DEVIDP_ALG`・`new FakeIdp(alg = JwsAlg.MlDsa65)`）。

## v0.5.25（秘密の値の暗号化の v2）

API の形が変わる（呼ぶ所を直す必要がある）。

- `SecretBox` の `encrypt`・`decrypt` に、文脈（`SecretBox.context(表, 列, 行の鍵)`）を渡す。書くのは v2（HKDF・AAD・鍵の ID）で、v1 も読む。
- `new SecretBox(secret, salt, previous)`: previous に前の secret（`SecretBox.previous(APP_SECRET_PREVIOUS)`）を渡すと、前の鍵の値も読める。
- `SecretRewrap.run`: 起動のときに、平文の列を暗号化して移し（`Plain`）、前の形式・前の鍵の値を今の鍵の v2 に書き直す（`Column`. bytea も可）。
- `SecretBox.hash`・`reveal`・`maskUrl`・`unmaskUrl`、`LinkClient.tokenContext` を足した。
- `LinkClient` の integration_token は、文脈を付けて暗号化する（`SecretRewrap.IntegrationToken` で書き直す）。
- APP_SECRET は `SecretBox.checkSecret`（32 文字以上）で確かめ、満たなければ起動しない。

## 次の版（v0.5.17 の次）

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
