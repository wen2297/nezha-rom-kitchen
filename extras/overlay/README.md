# 自訂覆蓋層放置目錄 (`extras/overlay/`)

您可以將個人客製檔案（例如開機動畫、自訂字體、鈴聲）依照分區路徑放進這個目錄，`build_rom.sh` 會在重打包 EROFS 前自動覆蓋寫入對應分區，日後每次升級新版 HyperOS 官改都會**自動延續**！

### 範例路徑

- **自訂開機動畫**：
  `extras/overlay/product/media/bootanimation.zip`
- **自訂系統字體**：
  `extras/overlay/product/fonts/MiSansVF.ttf`
- **自訂系統鈴聲**：
  `extras/overlay/product/media/audio/ringtones/custom.ogg`

支援的頂層分區目錄：`system/`、`system_ext/`、`product/`、`mi_ext/`。
（本 `README.md` 不會被複製進系統映像檔。）
