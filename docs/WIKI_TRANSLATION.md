# Wiki 多语言维护说明

中文 Wiki 是默认语言，现有中文源文件和页面路径保持不变。每篇英文页面与中文源文件使用同名文件配对，英文文件名在扩展名前加 `.en`，例如 `index.md` 与 `index.en.md`。静态国际化插件会将英文页面构建到 `/en/`，并在存在对应译文时提供指向该页面的语言切换入口。

## 新增页面

1. 新建中文页面，并在 `mkdocs.yml` 导航中登记。
2. 新建对应的 `.en.md` 页面。尚未翻译时，先使用统一的 `Translation pending` 占位内容。
3. 在国际化配置的 `nav_translations` 中添加中文导航名称及其英文名称。
4. 在项目根目录运行 `conda run -n mkdocs-wiki python -m mkdocs build --config-file docs/mkdocs.yml` 构建 Wiki。

翻译时保留技术标识符、注册表 ID、JSON 键名和代码示例，不翻译这些接口内容。
