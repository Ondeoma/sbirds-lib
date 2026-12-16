# MCP を Claude Code から OAuth で使えるようにする（設計: sruru を認可サーバーにする）

## 進み具合

- [x] sruru: アプリの MCP のリソースの URL（V24・管理画面）・resource と aud・リソースのアプリの sub・スコープ「スラッグ:read/write」・
      関門でリソースのアプリの決まりも確かめる・同意の足し合わせと文言（`McpResource`・`McpScopes`・`OidcRoutes`. テスト `McpOAuthSpec`）
- [x] sbirds-lib: JWT の確かめ（`sbirds.auth.McpAccessTokens`）・`SessionAuthBase` の 3 つ目の入口（`mcpTokens`・`findOAuth`）・
      `McpServer.Settings.oauth`（リソースのメタデータと 401 の `resource_metadata`）
- [x] 1 つのサービス（skea）で `mcpTokens`・`findOAuth`・`Settings.oauth` を入れ、手元の Claude Code でつながるかを確かめる
      （2026-12-16. Claude Code 2.1.348・`--client-id`・`--callback-port 53682`. sruru は localhost のポート違いを許さないので、
      ポートを固定して `http://localhost:53682/callback` を登録した. localhost を許すかは未決）
- [ ] sruru に「Claude（Web・Desktop）」のクライアントを作る（主に使うのは GUI のコネクタ. 公開・PKCE・スコープ `mcp offline_access`・
      redirect `https://claude.ai/api/mcp/auth_callback`・`https://claude.com/api/mcp/auth_callback`. コネクタの Advanced settings にクライアント ID を入れる）
- [ ] GUI のコネクタは Anthropic のサーバーから `/mcp` を呼ぶので、各サービスの `/mcp` と `/.well-known/oauth-protected-resource` に外から届くようにする
      （社内の網だけのサービスは、MCP のトンネルなどを考える）
- [ ] Claude Code（CLI）向けのクライアント（必要なら）. localhost の戻り先はポートの違いを許していないので、`--callback-port` で固定して登録する
      （2026-12-16 に、sruru の決まりはこのままにすると決めた）
- [ ] 全サービスに広げ、sruru の各アプリに MCP のリソースの URL を入れる
- [ ] 2 段目（CIMD）


## ねらい

今は、各サービスの `/mcp` は API キーを `Authorization: Bearer …` で受け取るだけで、利用者はサービスごとに画面でキーを発行し、
`claude mcp add … --header "Authorization: Bearer <キー>"` で手で設定している。

これを、Claude Code の `claude mcp add --transport http <名前> https://<サービス>/mcp` だけで、ブラウザで sruru にログイン・許可すれば
使えるようにする。MCP の認可の仕様（OAuth 2.1・RFC 9728・8414・8707・9068）の形にそろえる。

- **認可サーバーは sruru だけ**。各サービスの `/mcp` は「守られたリソース」で、sruru が出したアクセストークン（JWT）を確かめるだけにする。
- 今の API キーでの利用（skakapo の専用アカウント・サービスどうしの連携・手で発行したキー）はそのまま残す。

## なぜ sruru に寄せるか

- 同意・監査・取り消しが 1 か所にまとまる（「Claude Code にどのサービスを許しているか」を sruru の個人設定でまとめて見て、取り消せる）。
  各サービスに認可を持たせると、14 サービスに API キーが散らばる。
- sruru で利用者を止める・アプリへの利用を外すと、新しいトークンも refresh も出なくなる。
- ログインの決まり（パスキー・MFA・アプリごとの `require_mfa`・`ip_allow`・`restrict_access`）がそのまま効く。
- クライアントの自動登録（CIMD・動的登録）は外の URL を扱う重い所なので、作るのは sruru の 1 か所にしたい。
- sruru にはすでに、認可コード + PKCE・秘密の無いクライアント（`none`）・refresh・`at+jwt` のアクセストークン（jti を記録）・
  JWKS・照会（`/oauth2/introspect`）・デバイスフロー・アプリの登録（`applications`）がある。

## 全体の流れ

1. Claude Code が `https://skea.example.com/mcp` を呼ぶ → 401 と
   `WWW-Authenticate: Bearer resource_metadata="https://skea.example.com/.well-known/oauth-protected-resource"`
2. Claude Code がリソースのメタデータを読む → `authorization_servers: ["https://<sruru>"]`
3. Claude Code が sruru の認可サーバーのメタデータ（`/.well-known/oauth-authorization-server`）を読む
4. Claude Code が sruru の `/oauth2/authorize` をブラウザで開く（`resource=https://skea.example.com/mcp`・PKCE・`scope=skea:read skea:write`）
   → sruru でログイン（済んでいれば飛ばす）→ 同意の画面 → `http://localhost:<ポート>/callback` へ戻る
5. Claude Code が `/oauth2/token` でコードをアクセストークン（`aud` が skea の MCP の JWT）と refresh_token に替える
6. Claude Code が `Authorization: Bearer <JWT>` で skea の `/mcp` を呼ぶ → skea は JWKS で署名・`iss`・`aud`・期限・スコープを確かめ、
   `sub` から自分の利用者を引いて、その利用者の権限で動かす

## sruru で作るもの

### 1. 認可サーバーのメタデータ（RFC 8414）

- `GET /.well-known/oauth-authorization-server` は、もともとある（中身は OIDC の discovery と同じ。`S256`・`none` を含む）。

### 2. リソース（各サービスの MCP）の登録

- `applications.mcp_resource`（V24. 重ならない）。管理画面の「アプリ」で、そのアプリの MCP の URL（例: `https://skea.example.com/mcp`）を入れる。
  スコープは列に持たず、アプリのスラッグから決める（`skea:read`・`skea:write`。`McpScopes`）。
- resource を求められるのは、クライアントの設定のスコープに印の `mcp` があるクライアントだけ（`mcp` そのものはトークンに入らない）。
  resource を付けずにリソースのスコープだけを求めても出さない。resource を付けてスコープを省くと、そのリソースの read・write を求めたものとする。
  - sbirds-deploy でサービスを登録するときに、ここも入れる。
- `resource`（RFC 8707）が来たら、`mcp_resource` が一致するアプリを探す。無い・止めている・その利用者に使わせていない
  （`restrict_access` と `application_groups`）なら `invalid_target`。そのアプリの `require_mfa`・`ip_allow` も、ログインのときと同じに効かせる。
- 1 つの許可で 1 つのリソースにする（Claude Code はサービスごとに MCP を登録するので、それで足りる）。
- 関門（AuthGate）は、クライアントのアプリに加えてリソースのアプリでも確かめる（有効・IP・グループ・2 段階認証の必須）。
- 同意はクライアント（Claude Code）のアプリに残し、MCP のスコープは足し合わせる（skea に同意したあと stui に同意しても、skea の同意は消えない）。

### 3. アクセストークン（RFC 9068）

- 今の `accessToken`（`at+jwt`・jti を記録）を使い、リソースを求められたときは次のようにする:
  - `aud`: リソースの URL（`https://skea.example.com/mcp`）
  - `sub`: **リソースのアプリの `subMode` で作る**（そのサービスが OIDC のログインで受け取っている sub と同じにする。
    クライアント〈Claude Code〉の設定で作ると、サービス側の利用者と結び付かない）
  - `client_id`: Claude Code のクライアント
  - `scope`: 許したスコープ（`skea:read skea:write`）
  - 期限: 1 時間（`accessTokenTtl`）。refresh_token で延ばす（今の refresh の仕組み・家族ごとの失効をそのまま使う）
- 同意の画面: 「Claude Code（このパソコンで動くアプリ）が、あなたとして skea を読み書きします」と、リソースのアプリの名前・スコープ・
  戻り先のホストを出す。同意は今の同意の記録に「クライアント × リソースのアプリ」で残し、個人設定の「連携」に出して取り消せるようにする。
  取り消すと、その家族の refresh を失効させる。
- 監査: トークンの発行・refresh・取り消しを、リソースのアプリを付けて残す。

### 4. クライアント

- **1 段目: 前もって登録した公開クライアント**。`applications` に「Claude Code」（protocol `oidc`・秘密なし〈`none`〉・PKCE 必須・
  grant は `authorization_code` と `refresh_token`・`show_in_portal` は false）を 1 つ作る。
  - redirect_uri は `http://localhost/callback`・`http://127.0.0.1/callback` を登録する。公開クライアントの loopback のポートの違いは、
    もともと許している（RFC 8252 §7.3）。
  - 使い方: `claude mcp add --transport http skea https://skea.example.com/mcp --client-id <Claude Code のクライアントの id>`
    （Claude Code の `--client-id` は v2.1.30 以降）
- **2 段目: クライアントの自動登録**（`--client-id` を付けなくてもよくする）。
  - CIMD（Client ID Metadata Document。MCP の仕様で推している形）: `client_id` が https の URL で、sruru がその JSON を読んで
    クライアントとして扱う。DB に登録しない（読んだものを短い間だけ覚える）。外の URL を読むので sbirds-lib の SSRF の対策
    （`sbirds.net`）を通し、大きさ・時間に上限を付け、読める client_id のホストを管理画面で絞れるようにする。
    redirect_uri は loopback か、client_id の URL と同じホストの https だけ。
  - 動的登録（RFC 7591）は、表と掃除とレート制限が要るので、CIMD で足りない相手が出てきたら考える。

## sbirds-lib で作るもの

### 5. リソースのメタデータ（RFC 9728）

- `McpServer.Settings.oauth`（`OAuthResource`）を渡すと、`McpServer.routes` が `GET /.well-known/oauth-protected-resource`（と `…/mcp`）を出す:
  ```json
  {"resource": "https://<サービス>/mcp",
   "authorization_servers": ["https://<sruru>"],
   "scopes_supported": ["<サービス>:read", "<サービス>:write"],
   "bearer_methods_supported": ["header"]}
  ```
- `/mcp` の 401 の `WWW-Authenticate` に `resource_metadata` を足す。sruru の URL は、各サービスがすでに持っている `OIDC_ISSUER` を使う。

### 6. sruru の JWT の確かめ

- `sbirds.auth.McpAccessTokens`（`OidcClient.checkSignature` で JWKS の取得・取り直しを使い回す）:
  - `typ` が `at+jwt`・`iss` が `OIDC_ISSUER`・`aud` が自分の MCP の URL・`exp`（時計のずれは 60 秒まで）・`scope`
  - `alg` は sruru の署名のもの（`none`・HS 系は通さない）
- `SessionAuthBase` に `mcpTokens`（上のもの）と `findOAuth(grant, req)` を足した。Bearer が JWT の形なら確かめて `findOAuth` で持ち主を引き、
  API キーの形なら今までどおり。MCP のツールは同じ Authorization で自分の REST を呼ぶので、REST でも同じトークンが通る。
  各サービスは `findOAuth` で、JWT の `sub` で利用者を引く（`app_user.sub`）。
  - サービスにまだ居ない利用者（そのサービスに一度もログインしていない人）は、`AUTO_CREATE_USERS` の決まりに従う
    （true なら作る。false なら 403「先にこのサービスにログインしてください」）。
  - 止めた利用者（IdP の失効を受けたもの）は通さない。
  - スコープ: `<サービス>:read` で読むツール、`<サービス>:write` で書くツール。今の API キーの read・write の判定に写す。
  - 監査では、経路を `mcp-oauth`（クライアントの id 付き）として、API キーでの `mcp` と分ける。
- 取り消しの効き: JWT は最長 1 時間（期限まで）は使える。すぐ止めたい場面（利用者の停止）は、今の IdP の失効の知らせで利用者を止めるので、
  そこで効く。照会（`/oauth2/introspect`）を毎回呼ぶのは、sruru に負荷が寄るのでしない。

## 各サービスでの作業

- sbirds-lib の版を上げる。
- `SessionAuth`（`SessionAuthBase` を継ぐもの）で `mcpTokens = Some(new McpAccessTokens(oidc, "<公開の URL>/mcp"))` と `findOAuth`
  （sub で利用者を引き、`grant.canWrite` で書けるかを決めた Principal を返す. 居ない人・止めた人は None）を書く。
- `McpServer.Settings` に `oauth = Some(OAuthResource("<公開の URL>/mcp", OIDC_ISSUER, List("<スラッグ>:read", "<スラッグ>:write")))`。
- `/.well-known/oauth-protected-resource` が画面（SPA）の振り分けに取られないことを確かめる（`Spa.routes` より前に MCP の routes を置く）。
- DB のマイグレーションは要らない。
- sruru の管理画面（または sbirds-deploy）で、各アプリに MCP の URL とスコープを入れる。

## 段取り

1. sruru: 認可サーバーのメタデータ・`applications` の MCP のリソース・`resource` と `aud`・リソースのアプリの sub・loopback のポート・
   同意の画面と取り消し・「Claude Code」のクライアント
2. sbirds-lib: リソースのメタデータ・401 の `resource_metadata`・JWT の確かめ・MCP の認証で JWT を受ける
3. 1 つのサービス（skea）で、手元の Claude Code からつながるかを確かめる（Claude Code の `--client-id` には、設定が使われない不具合の報告がある
   〈anthropics/claude-code#68853〉ので、先に確かめる）
4. 全サービスの lib を上げ、sruru に各アプリの MCP の URL を入れ、社内・大阪に反映する
5. 2 段目（CIMD）

## 決めること

1. スコープの形: サービスごとの `<スラッグ>:read`・`<スラッグ>:write` にした（同意がサービスごとに分かれる）。
2. Claude Code に書き込みを許すか（案: 許す。同意の画面で利用者が選ぶ。read だけを既定にする案もある）。
3. アクセストークンの期限（案: 1 時間）と refresh の期限（案: 今の OIDC のアプリと同じ）。
4. サービスに居ない利用者を作るか（案: `AUTO_CREATE_USERS` に従う）。
5. sweka・sruru 自身の `/mcp` も同じにするか（案: sruru の `/mcp` は今の sruru の API トークンのまま。sweka は後で）。
6. 今のサービスどうしの OAuth 連携（`OAuthProvider`・`LinkClient`。skea → stui など）も、いずれ sruru に寄せるか
   （案: 今回は MCP だけ。寄せるなら、トークン交換〈RFC 8693〉で考える）。
