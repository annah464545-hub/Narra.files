# Narra Files

個人用のファイルマネージャー（ESファイルエクスプローラー風・安全重視）。

## 方針

- 広告・トラッキングなし。通信はユーザーが明示的に使う機能（今後のLAN/クラウド）だけ
- 削除はゴミ箱経由（復元可能）。上書き・削除は確認ダイアログあり
- 署名キーは GitHub Secrets にのみ保管（リポジトリには置かない）

## 現在の機能（0.3.13）

- ストレージ一覧（内部ストレージ・SDカード）と容量表示
- フォルダ閲覧（リスト/グリッド、並び替え、隠しファイル表示）
- コピー・移動・貼り付け（競合時は上書き/スキップ/別名を選択）
- 削除（ゴミ箱へ移動・復元・完全削除）
- 名前変更、新規フォルダ/ファイル作成、プロパティ表示
- 名前検索（再帰、キャンセル可）
- 圧縮（zip / 7z）・解凍（zip / 7z / rar / tar 系、zip-slip 対策あり。RAR形式での圧縮はライセンス上不可）
- 種類別アイコン表示（色と形と拡張子ラベルで判別。APKは実アイコン表示、プレイリスト・表計算・コード等も区別）
- ファイルを開く（他アプリ連携）・共有・テキスト編集
- ブックマーク、最近使ったフォルダ
- 画像・動画のサムネイル表示

## ビルド

GitHub Actions（`.github/workflows/main.yml`）で release APK をビルドします。

初回だけ署名キーの用意が必要です：

1. Actions タブで「Make signing key (one-time)」を実行し、artifact `new-keystore` をダウンロード
2. Settings > Secrets and variables > Actions に登録：
   - `KEYSTORE_B64`：keystore.b64.txt の全文
   - `KEYSTORE_PASSWORD` / `KEY_PASSWORD` / `KEY_ALIAS`：password.txt の値
3. `main.yml` のビルドが緑になれば完了。手元の鍵ファイルは削除してよい（Secrets が正）

## 今後の予定

- アプリ管理（APKバックアップ）、容量分析
- LAN（SMB/FTP）、WebDAV、FTPサーバー
- 二画面表示
