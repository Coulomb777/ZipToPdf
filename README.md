# ZIP to PDF (Android)

複数ZIPを選択し、ZIP直下にある画像ファイルをファイル名の自然順で並べ、ZIP名と同じPDFに変換するAndroidアプリです。

## 仕様
- Kotlin / Android
- ZIP複数選択
- ZIP内の直下のみ対象（サブフォルダは対象外）
- JPG / JPEG / PNG / GIF / WEBP / BMP
- 自然順：`1.jpg`, `2.jpg`, `10.jpg`
- ZIPごとに1PDF
- 選択した保存先の中に `ZIP_to_PDF` フォルダを作成
- 既存PDFと名前が重複する場合は `_2`, `_3` を付けて上書きを回避
- PDFはA4縦、画像は縦横比を維持して中央配置
- GIFはPDF仕様上、静止画として出力

## ビルド
Android Studioでこのフォルダを開き、Gradle同期後に `app` を実行してください。
JDK 17 / Android SDK 35 が必要です。

## 操作
1. 「ZIPファイルを選択」で複数ZIPを選択
2. 「PDF保存先フォルダを選択」で保存先の親フォルダを選択
3. 「PDF変換を開始」
4. 保存先の中の `ZIP_to_PDF` を確認

## GitHub ActionsでAPKをビルド

1. このZIPを展開して、中身をGitHubリポジトリのルートにアップロードします（`app`、`build.gradle.kts`、`.github` など）。
2. GitHubリポジトリの **Actions** タブを開きます。
3. `Build Android APK` を選び、**Run workflow** を実行します。
4. 実行が成功したら、実行結果の **Artifacts** にある `ZipToPdf-debug-apk` をダウンロードします。
5. ダウンロードしたZIPを展開し、`app-debug.apk` をAndroid端末に転送してインストールします。

`main` または `master` ブランチへのpushでも自動ビルドします。
このWorkflowは署名済みリリースAPKではなく、端末テスト用のdebug APKを生成します。
