# plugin-sitemap

Halo 的站点 Sitemap 链接生成插件

安装插件之后会提供一个 `http://your-host/sitemap.xml` 的链接作为站点地图索引，并按来源生成 `http://your-host/sitemaps/{name}-{page}.xml` 子站点地图。站点地图快照会保存到磁盘，访问时直接读取；超过刷新间隔后会先返回旧快照并在后台重建。自动刷新间隔可在插件设置中调整，默认 6 小时。

在 Halo 插件详情页的「概览」选项卡中，可以查看缓存状态、生成文件和收录 URL，手动重建或清理缓存，并调整自动刷新间隔。

其他插件可以通过 `SitemapSource` 扩展点向站点地图提供公开页面链接，接入方式见 [开发文档](docs/developer.md)。

扩展点 API 坐标：`run.halo.sitemap:api:1.4.0`（Maven Central）。`main` 分支推送会发布 `gradle.properties` 中的 SNAPSHOT 版本，推送 `v*` 标签会发布对应的正式版本。

## 使用方式

1. 下载，目前提供以下两个下载方式：
    - GitHub Releases：访问 [Releases](https://github.com/halo-sigs/plugin-sitemap/releases) 下载 Assets 中的 JAR 文件。
    - Halo 应用市场：<https://halo.run/store/apps/app-QDFMI>。
2. 插件安装和更新方式可参考：<https://docs.halo.run/user-guide/plugins>。

## 开发环境

```bash
git clone git@github.com:halo-dev/plugin-sitemap.git

# 或者当你 fork 之后

git clone git@github.com:{your_github_id}/plugin-sitemap.git
```

```bash
cd path/to/plugin-sitemap
```

```bash
./gradlew build
```

修改 Halo 配置文件：

```yaml
halo:
  plugin:
    runtime-mode: development
    classes-directories:
      - "build/classes"
      - "build/resources"
    lib-directories:
      - "libs"
    fixedPluginPath:
      - "/path/to/plugin-sitemap"
```
