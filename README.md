# GeoLogger

歩いた場所を Android 端末に記録し、自分のサーバーへ送り、CSV / GPX / GeoJSON で
書き出せる位置情報ロガー。Kotlin + Jetpack Compose の素の Android アプリで、
Google Play 開発者サービスは使っていません。

**[→ 配布ページ（使い方とダウンロード）](https://fetuin.moo.jp/geologger-apk/)**

Pebble ウォッチフェイス「GPS Trail」の送信部分を Android 単体で使えるように
作り直したものです（ウォッチフェイスの時計表示はありません）。

| | |
|---|---|
| 対応 | Android 8.0 以上（minSdk 26 / targetSdk 36） |
| 蓄積 | 端末内の SQLite。数十万点ためても耐える設計 |
| 送信 | 自分のサーバーへ POST。圏外ぶんは溜めて後で送る |
| 書き出し | CSV / GPX / GeoJSON、共有またはダウンロードへ保存 |
| 地図 | 記録した座標だけで軌跡を描画（タイルを読まないのでオフライン可） |
| 歩行 | 歩数センサーで歩行を検知（手動でも開始・終了可）。1回ごとの距離・時間・速度・歩数・歩幅と推移グラフを端末に残す（送信はしない） |
| 表示 | 英語 / 日本語（既定は端末の言語） |

## ビルド

必要なのは JDK 17 以上（JDK 21 で確認）と Android SDK（platform 36 / build-tools 36.0.0）。
Gradle はラッパーが用意します。

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew testDebugUnitTest     # 単体テスト 65 件
./gradlew assembleDebug         # app/build/outputs/apk/debug/
./gradlew assembleRelease       # 署名設定があれば署名済みで出る
./gradlew lintRelease           # app/build/reports/lint-results-release.html
```

### 署名について

`assembleRelease` は、リポジトリ直下に `keystore.properties` があればそれを読んで署名します。

```properties
storeFile=geologger-release.jks
storePassword=...
keyAlias=geologger
keyPassword=...
```

**鍵ファイルと `keystore.properties` はリポジトリに含めていません**（`.gitignore` 済み）。
公開リポジトリに署名鍵を置くと、第三者があなたのアプリを装った更新版に署名できてしまうためです。
手元で保管してください。鍵を失うと、既存のインストールへ上書き更新できなくなります。

無い場合は未署名でビルドされます（`assembleDebug` は常に debug 鍵で署名されます）。

### 依存バージョン

AGP 8.13.2 / Kotlin 2.2.20 / Compose BOM 2025.09.00 / compileSdk 36 (Android 16) に
固定しています。これより新しい Compose BOM は **compileSdk 37 と AGP 9 系** を要求するので、
上げるときは AGP・Gradle・compileSdk をまとめて更新してください。
targetSdk 36 のアプリは Android 17 端末でもそのまま動きます。

`settings.gradle.kts` では Maven Central のミラー（Google 運用）を先に引くようにしています。
本家が 429 を返す回線で詰まったときの保険で、不要なら消して構いません。

### アイコン

`tools/make_icons.py` で各密度の前景 PNG と配布ページ用の見本を生成します。
アダプティブアイコンの前景に文字（usepocket）を入れたいので、ベクターではなく PNG です。
`tools/make_ogimage.py` は配布ページの OG 画像（`docs/og.jpg`）を作ります。

```bash
python3 tools/make_icons.py
python3 tools/make_ogimage.py
```

## サーバーとのやりとり

```
POST application/x-www-form-urlencoded

1件  mode=add&id=..&pw=..&lat=35.680000&lon=139.761600[&c=A1B][&t=1791357596]
一括  mode=add&id=..&pw=..&d=35.680000,139.761600,A1B[,1791357596]&d=...
```

- `note` は送りません（受け側が 400 を返す仕様のため）
- `t`（測位時刻）は **Settings → Sending → Send timestamps** で切り替え。
  サーバーが未対応のうちに on にすると全送信が 400 で失敗します
- リダイレクトは追いません（`instanceFollowRedirects = false`）。`http://` だと 301 で
  `https://` に飛ばされ、POST が GET に変わって本文が失われるためです。URL は `https://` で
- 応答が 2xx なら送信済みとして記録。4xx は「直しても直らない」と判断して自動再送を止めます
  （設定を直すか「Upload now」で再開）。5xx や通信エラーは次の機会に自動で再送します

### Perl で受ける場合の注意

分類コードを空にすると、`t` を送らない設定では `d` の末尾がカンマになります
(`35.680000,139.761600,`)。**Perl の `split` は末尾の空フィールドを捨てる**ので、
項目数チェックが誤作動します。`split /,/, $d, -1` のように limit に `-1` を付けてください。

## 送信の方式

| | Send every fix | Send in batches |
|---|---|---|
| 通信回数 | 点ごとに1回 | 指定数ごとに1回 |
| サーバー上の時刻 | 実測時刻に近い | `t` を送らないと全点が同じ時刻になる |
| 電池 | やや食う | 有利 |

まとめ送りは **指定数（5〜50）に達したときだけ** 送ります。停止中は点が溜まらないので、
待ち続けて電池を無駄にすることはありません。その代わり、歩いて途中でやめると半端なぶん
（最大で設定数−1）は次に動くまで端末に残ります。すぐ送りたいときは Log タブの
「Upload now」を押してください。まとめ送りから毎回送信に切り替えたときも、
溜まっていたぶんはその場で送られます。

## 移動判定

両方式に共通で、**最後に記録した点から設定距離（既定30m）以上離れるまでは記録も送信も
しません。**

基準を「直前の測位」ではなく「最後に記録した点」にしているのが要点です。直前と比べる方式だと、
閾値未満の移動を繰り返したときに永遠に基準を超えず、何キロ歩いても1点も残りません。
この違いは単体テストで対比を取っています（29m刻みで145m進んだとき、正しい実装は3点、
直前比較だと1点）。

## 位置情報の取り方

Google Play 開発者サービスは使わず、プラットフォームの `LocationManager` で済ませています。
依存が増えず、GMS の無い端末でも動きます。

- Android 12 以降は `FUSED_PROVIDER`
- それ未満は `GPS_PROVIDER` と `NETWORK_PROVIDER` の両方を受ける
  （High accuracy を on にすると GPS のみ）

記録は前景サービス（`foregroundServiceType="location"`）で行います。止まったあとの
立て直しは三段構えです。

| 止まり方 | 戻し方 |
|---|---|
| OS がサービスだけを落とした | `START_STICKY` でそのまま再生成される |
| 端末を再起動した | `BootReceiver` が `BOOT_COMPLETED` を受けて開始し直す |
| アプリを更新した | 同じく `MY_PACKAGE_REPLACED` で開始し直す |
| それでも落ちていた | アプリを開いたときに検知して開始し直す |

`START_STICKY` だけでは端末の再起動に対応できません（プロセスごと消え、誰も
開始し直さないため）。再開するのは「直前まで記録していた」ときだけで、自分で
止めていた場合は再起動しても始まりません。

再起動時に位置情報の権限が「常に許可」でなくなっていると再開できないので、
理由を記録して Log タブに出します。設定上は記録中なのにサービスが動いていない
場合も、Log タブの先頭が赤くなって分かるようにしてあります。

## 歩行アクティビティー（1.2〜）

端末の歩数センサー（`TYPE_STEP_DETECTOR`、無ければ `TYPE_STEP_COUNTER`）を読みます。
Activity Recognition API（Play 開発者サービス）は使いません。Android 10 以降は
「身体活動」（`ACTIVITY_RECOGNITION`）の権限が要り、無くても位置の記録は普段どおり動きます。

```
止まっている ─(20秒以内に20歩)→ 歩行中 ─(60秒歩かない)→ 一時停止
一時停止 ─(また20秒以内に20歩)→ 歩行中（同じ1回の続き）
一時停止 ─(最後の1歩から3分)→ 終了。2分未満または150歩未満なら残さない
```

- **歩行中だけ測位を 5 秒ごと・高精度に**し、一時停止や終了で元の間隔に戻します
- **保存とサーバー送信は今まで通り**です。歩行中の速い測位は、前回保存処理へ回してから
  設定間隔が経ったものだけを従来の移動判定へ回します（`SaveThrottle`）。歩行の記録自体も送りません
- 距離は歩行中の測位から計算します。基準点から 10m 以上離れたぶんだけ足す方式なので、
  止まっているときの GPS のぶれは距離になりません。精度 ±35m より悪い測位と、
  時速約 25km より速い区間（乗り物）は足しません。一時停止をはさむと基準点を捨てるので、
  歩いて駅へ行き電車に乗った、という場合も電車の移動は入りません
- GPS がほとんど取れなかった歩行（屋内・地下）は、歩数 × 0.7m の見積もりを「~」付きで出します
- 判定の数値は `walk/Walk.kt` の `WalkRules` にまとめてあります
- 歩行中の途中経過は 15 秒ごとに DB へ書くので、途中でアプリが落ちてもそこまでは残ります
  （次にサービスが起きたときに1回分として閉じます）
- 歩数の検知は記録中（前景サービスが動いているあいだ）だけ行います

### 1.3 で足したもの

- **手動の開始・終了**: Walks タブの「Start walk / End walk」。手動の歩行は自動では一時停止も
  終了もせず、そのあいだ測位は 5 秒ごとのまま。距離は乗り物の区間だけ除いて常に足します。
  自動の歩行の途中で「Start walk」を押すと、その歩行を手動に切り替えて続けます。
  手で始めた・終えた歩行は短くても必ず残します。自動検知がオフでも手動の歩行中は歩数センサーを使います
- **推移**: 歩行中 10 秒ごとに距離・歩数の累計を `walk_samples` に残し、1分以上の区間
  （点が50個ほどになるよう30秒単位で伸ばす）に区切って速度と歩幅を出します（`walk/WalkSeries.kt`）。
  歩幅 = 区間の距離 ÷ 区間の歩数。20歩未満の区間と 2.5m を超える歩幅は出しません
- **詳細画面**: 平均歩幅・ピッチと、速度・歩幅の2枚のグラフ（目盛りが違うので重ねない）。ここから削除
- **表示言語**: `i18n/I18n.kt`。文言は呼ぶ場所で `tr("English", "日本語")` と並べて書きます。
  `I18n.mode` は Compose の状態なので、切り替えるとその場で描き直されます。通知の文言も同じ関数

### 1.4 で足したもの

- **歩き・走りらしくない歩行を残さない**（`WalkQuality`、数値は `WalkRules.QUALITY_*`）。
  自動で見つけた歩行のうち、平均速度 3km/h 未満か 20km/h 超、歩幅 30cm 未満か 2m 超、
  ピッチ 60歩/分 未満のものは終了時に捨てます。速度とピッチは一時停止していた時間を除いて測ります
  （`WalkEvent.Ended.activeMs`）。GPS がほとんど無い歩行はピッチだけで判断します。手動の歩行には当てません
- 1.3 までに残った、基準に合わない自動の歩行は、歩行タブに件数と「まとめて削除」を出します
  （保存済みの記録には一時停止の時間が無いので、全体の時間で判定します）

### 1.5 で足したもの

- **残す条件を設定に**（`WalkCriteria`、Settings の「Walk criteria / 歩行として残す条件」）。
  最低の距離（既定 500m）・最低の時間（既定 5 分）を足し、速度・歩幅・ピッチの上下限も
  決まった選択肢から選べる（0 = オフ）。保存は `wc.*` のキー。距離は GPS が無ければ歩数からの見積もりで見る。
  条件を変えると、歩行タブの「まとめて削除」の件数も新しい条件で数え直す
- **最近の歩行を比べる**（`ui/WalkCompareScreen.kt`）。最大3回分の推移を重ねる。
  横軸は歩き始めからの距離（100m 以上の区間）か時間、縦軸は速度・歩幅・ピッチ
  （`WalkSeries.profile`）。区間の長さはいちばん長い歩行に合わせてそろえる。
  色は dataviz の検証でどの組み合わせでも見分けられた3色（`SeriesColors`）で、選んだ歩行についていく
- 詳細画面にピッチの推移グラフを追加

### 1.6 で足したもの

- **歩行の道すじを地図に**: 詳細画面に国土地理院の地図（地理院タイル）と道すじ。歩行中の約5秒ごとの
  測位を `walk_track` 表に残して描く（サーバーへは送らない）。地図は WebView で同梱の Leaflet 1.9.4
  （`app/src/main/assets/map/`、BSD-2、`LICENSE-leaflet.txt`）。1.6 より前の歩行は、その時間に保存した点で代わりに描く
- **歩行中の送信を間引く**: 歩行の途中（一時停止中も含む）は、サーバーへ送る点を設定の
  「歩行中の送信」（`walkUploadMin`、既定 5 分、0 = 普段と同じ）ごとに1点まで（`SaveThrottle.intervalSec`）。
  あわせて普段の測位でも間引くようにした。測位を登録し直した直後（歩行の一時停止・終了で普段の測位に
  戻したとき）は OS が最短間隔を待たずに1回届けるため、1.5 まではここで余分な点が送られていた

### 1.7 で直したもの

- **歩行の地図が実機で出なかった**のを作り直した。1.6 は assets の HTML を file:// で開き、
  読み込み完了後に showTrack を呼んでいた。1.7 は `WalkMap.kt` の `buildMapHtml` で leaflet.css・leaflet.js・
  道すじのデータを walkmap.html に埋め込んだ1枚の HTML を作り、`loadDataWithBaseURL`（https の仮の基準 URL）で開く
- 地図の下に状態（読み込み中／N 点を表示／失敗の理由）を出す。ページは `GLMAP-OK n` / `GLMAP-ERR …` を
  console に出し、`WebChromeClient.onConsoleMessage` で受ける
- 8 秒たっても地図が出ないかエラーなら、地図タブと同じ `TrailCanvas`（地図画像なし）で道すじを描く

### 1.7.1 で直したもの

- **歩行の地図が真っ黒だった本当の原因**: Compose の AndroidView に入れた WebView は既定で「中身に合わせる」
  大きさ（WRAP_CONTENT）になり、ページの `height: 100%` が 0 になって Leaflet の地図が高さ 0 で作られていた
  （1.7 で「646 点」と出ていたのに真っ黒だった）。WebView の layoutParams を MATCH_PARENT にし、
  `#map` に `min-height: 300px` を付けた
- ページは表示から 1.5 秒後に地図の大きさを `GLMAP-SIZE 幅x高さ vp=…` で知らせ、状態の行に出す。
  高さが 50px 未満なら内蔵の描画（TrailCanvas）に切り替える

### 1.8 で足したもの

- **1分ごとの歩数**: 歩数センサーの歩数（1歩ごと、最大10秒まとめて届く）を `StepAccumulator` で分ごとに足し、
  1分おきに `step_minutes`（t = 分の先頭の秒）へ書き出す。センサーを聞いている区間を `step_monitor` に残し、
  1分おきに終わりを延ばす（歩数 0 と「計測していない」を区別するため）。7日より古いものは消す。DB 版 5
- 歩行タブに「歩数（直近3時間）」の棒グラフ（`ui/StepsChart.kt`）。1本 = 1分、横軸は5分おきに目盛り・
  30分おきに時刻、計測していなかった分は灰色の帯。触れた分の歩数を出す
- **地図をモノクロに**（地図画像だけ CSS の grayscale。道すじの色はそのまま）
- **地図タブにも地図**: `TrackMap`（`WalkMap` を一般化）に、点ごとの小さな丸と、タップでいちばん近い点を選ぶ機能
  （`GLMAP-PICK i` → 画面の選択、画面から `select(i)`）。地図が出せなければ従来の `TrailCanvas`
- **音声案内**: 設定「歩行の開始・終了を音声で知らせる」（`walkVoice`、既定オフ）。TextToSpeech で
  「歩行を開始しました」「歩行を終了しました。1.2キロメートル、15分でした。」（記録に残る歩行だけ距離と時間）。
  音楽の上に割り込む用途（USAGE_ASSISTANCE_NAVIGATION_GUIDANCE）。Android 11 以降のためマニフェストに
  `TTS_SERVICE` の `<queries>` を足した

### 1.8.1 で直したもの

- 歩数のグラフがアプリを起動し直すまで更新されなかった。原因は3つ: サービスが歩数を DB に書く前に
  知らせていた／歩数 0 の分は知らせていなかった（3時間の範囲が進まない）／裏から戻ったときに読み直していなかった。
  サービスは書き終えてから毎分 `BROADCAST_STEPS` を送り、画面は歩数だけ読み直す（`loadStepBins`）。
  歩行タブを開いているあいだは1分おきにも読み直し、`onStart` で画面全体を読み直す

DB は版 2 で `walks` 表、版 5 で `step_minutes`・`step_monitor` 表、版 4 で `walk_track` 表、版 3 で `walks.manual` と `walk_samples` 表を足しました
（`points` には手を付けていません）。

## ファイル構成

```
app/src/main/java/com/usepocket/geologger/
  MainActivity.kt            画面の土台、権限の要求、各操作の配線
  geo/Geo.kt                 距離・書式・移動判定          ← 単体テスト対象
  net/Protocol.kt            送信本文の組み立て・応答判定   ← 単体テスト対象
  net/Uploader.kt            送信キューを流す（HttpURLConnection）
  data/PointDb.kt            SQLite（SQLiteOpenHelper）
  data/Prefs.kt              設定（SharedPreferences）
  service/LocationService.kt 前景サービスと測位の取り込み
  service/BootReceiver.kt    再起動・アプリ更新のあとに記録を再開する
  walk/Walk.kt               歩行の判定・距離・書式            ← 単体テスト対象
  walk/StepSource.kt         歩数センサーの読み取り
  walk/WalkSeries.kt         速度・歩幅の推移、平均歩幅・ピッチ    ← 単体テスト対象
  i18n/I18n.kt               英語 / 日本語の切り替え
  export/Formats.kt          CSV / GPX / GeoJSON の整形    ← 単体テスト対象
  export/Exporter.kt         書き出し・共有・ダウンロード保存
  ui/                        Compose の画面（Log / Walks / Map / Export / Settings）
app/src/test/                単体テスト 65 件
docs/                        配布ページ一式（そのままサーバーへ上げる）
tools/make_icons.py          アイコン生成
```

## 容量の目安

1点あたり約 50 バイト（索引込みで 80 バイト程度）。1分間隔で歩き続けても
1日あたり 1,440 点＝約 115KB なので、数年ぶん溜めても数十MBです。
Settings → Stored data から「30日より古い送信済みの点」をまとめて削除できます。

## 既知の制約

- メーカー独自の省電力機能（Xiaomi、Huawei など）が前景サービスを止めることがあります。
  Settings の一番下から「電池最適化の対象外」に設定できます
- 軌跡の描画は新しい 1,200 点まで。それ以上は古いぶんを省いて描きます
- 認証は ID とパスワードを本文に入れて送るだけです。HTTPS なので通信路では読まれませんが、
  端末内の設定には平文で入ります
- リリースビルドは難読化を切っています（縮小と最適化は有効）。不具合時に
  スタックトレースのクラス名がそのまま読めるようにするためです

## 配布

一般公開の配布ページと APK は **https://fetuin.moo.jp/geologger-apk/** に置いています。
`docs/` の中身がそのまま設置用の一式です。

```
docs/
  index.html              配布ページ（説明・入れかた・データと権限・更新履歴・アクセスカウンター付き）
  GeoLogger-release.apk   配布する APK
  og.jpg                  OG 画像（1200x630 / JPEG）
  icon-512.png            アイコン
  screen-walks.jpg        画面写真（歩行タブ、幅 640px）
  screen-map.jpg          画面写真（地図タブ、幅 640px）
```

更新するときの手順:

1. `./gradlew assembleRelease` でビルド
2. 出てきた APK を `docs/GeoLogger-release.apk` に同じ名前で上書き
3. `docs/index.html` を直す
   - バージョン表記（「バージョン X ・ 約 1.5 MB ・ Android 8.0 以上」）
   - 「技術的なこと」にある APK の SHA-256（`sha256sum docs/GeoLogger-release.apk`）と版
   - 「更新履歴」の表に1行足す
4. コミットして、`docs/` の中身をサーバーの `geologger-apk/` へ上げる

ページ内のリンクはすべて相対なので、フォルダごと別の場所へ移しても動きます。
ただし OG 画像の URL は絶対パスで書く必要があるため、設置先を変えるときは
`index.html` の `og:image` / `og:url` / `canonical` を直してください。

アクセスカウンターは自作の CGI（`https://usepocket.com/api/counter.cgi`）を
`?page=geologger-android` で呼んでいます。IP ごとに重複を除く作りなので、
読み込みのたびに1回呼ぶだけでよく、リロードで増えません。
カウンターが落ちている場合は表示を隠すだけで、ページの邪魔はしません。

## ライセンス

MIT License（[LICENSE](LICENSE)）

作: [usePocket](https://usepocket.com)
