# 站点规则（JSON）

与 Windows 版 `jmdownloader/gallery/rules/*.json` 同一格式，App 会加载：

1. APK 内置的 `assets/rules/*.json`
2. 应用私有目录 `files/gallery/rules/*.json`
3. 应用外部目录 `Android/data/com.jmcomic.android/files/rules/*.json`

两种模式：

- `"mode": "json"`：请求返回 JSON，用受限 JSONPath（`$`、`.field`、`['field']`、`[0]`、`[*]`）取值。
- `"mode": "html"`：请求返回 HTML，用 CSS 选择器 + `attr` + `regex` / `replace` 提取。

模板占位符：`@tags`、`@page`、`@offset`、`@limit`、`@period`、`@rating`、`@sort`。

限制：仅 GET / http(s)；单个文件 ≤ 128 KB；最多 50 条规则；同 id 覆盖内置站点需要 `"override": true`。规则加载失败不会影响 App 启动，可以在设置页查看错误。
