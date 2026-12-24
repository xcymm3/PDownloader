# 主页和底部导航 SVG 预览

应用使用 Android VectorDrawable。生成脚本直接从 `app/src/main/res/drawable/` 下的 `toolbar_home.xml` 和 `nav_browse.xml` 读取主页和浏览图标的路径。

- `home.svg` 对应地址栏左侧的圆角小屋。
- `browse.svg` 以弧形留白表现地球经纬线，代表浏览网页。
- `downloading.svg`：闭合圆环与向下箭头，代表下载中。
- `downloaded.svg`：带勾选的文件夹，代表已下载。
- `preview.svg` / `preview.png`：浅色、深色主题下的三种选中状态预览。实际底栏仅显示图标。

图标使用 24×24 网格和 `currentColor`，便于主题着色。

使用 `pip install resvg-py` 安装绘图依赖后，在项目根目录运行 `python docs/design/bottom-navigation/generate_preview.py` 可重新生成预览。脚本使用 Windows 微软雅黑字体。
