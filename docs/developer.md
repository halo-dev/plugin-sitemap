# 开发文档

## 如何扩展 Sitemap 数据源

从 sitemap 插件 v1.4.0 开始，支持通过扩展点向站点地图提供页面链接。其他插件发布的文档、瞬间、论坛帖子等内容都可以通过这种方式加入 `/sitemap.xml`。

### 步骤 1：引入 API 依赖

在你的插件项目中添加 sitemap API 依赖（确保 Gradle 仓库包含 `mavenCentral()`）：

```groovy
dependencies {
    compileOnly 'run.halo.sitemap:api:1.4.0'
}
```

如果测试代码会加载 API 类型，还需要把同一依赖加入测试编译和运行时类路径：

```groovy
dependencies {
    testCompileOnly 'run.halo.sitemap:api:1.4.0'
    testRuntimeOnly 'run.halo.sitemap:api:1.4.0'
}
```

将 `1.4.0` 替换为实际使用的 sitemap 插件版本。请使用 `compileOnly`，不要将 API 打包进消费方插件：`SitemapSource` 和 `SitemapEntry` 由 sitemap 插件在运行时提供，重复打包会在插件类加载器隔离下产生两份接口类型，导致扩展无法被发现。

正式版直接从 Maven Central 获取。验证尚未发布的版本时，可添加 Central Portal Snapshots 并使用根目录 `gradle.properties` 中的 SNAPSHOT 版本：

```groovy
repositories {
    maven {
        url = uri('https://central.sonatype.com/repository/maven-snapshots/')
        mavenContent {
            snapshotsOnly()
        }
    }
    mavenCentral()
}
```

sitemap 仓库推送 `main` 分支时会发布 `gradle.properties` 中的 SNAPSHOT 版本，推送 `v*` 标签时会发布标签对应的正式版本，例如 `v1.4.0` 发布 `run.halo.sitemap:api:1.4.0`。

### 步骤 2：实现 `SitemapSource`

创建一个类实现 `run.halo.sitemap.SitemapSource`，返回该插件中公开可访问的页面链接：

```java
package run.halo.moments;

import reactor.core.publisher.Flux;
import run.halo.sitemap.SitemapEntry;
import run.halo.sitemap.SitemapSource;

public class MomentsSitemapSource implements SitemapSource {

    @Override
    public String name() {
        return "moments";
    }

    @Override
    public Flux<SitemapEntry> list() {
        return Flux.just(
            new SitemapEntry("/moments/hello"),
            new SitemapEntry("/moments/world")
        );
    }
}
```

接口说明：

- `name()` 必须全局唯一，且只包含小写字母、数字和连字符，例如 `moments`、`docsme-docs`。该值会用于子 sitemap 路径 `/sitemaps/{name}-{page}.xml`，发布后请保持稳定。
- 内置来源使用了 `posts`、`pages`、`categories`、`tags`、`list-pages`，第三方来源应避免同名；名称冲突时只保留先被发现的来源并记录警告。
- `loc` 返回原始 URL 或站内路径，不需要拼域名、不需要做 XML 转义。推荐返回以 `/` 开头的站内路径，由 sitemap 插件根据当前站点地址解析。`loc` 需是符合 URI 规范的地址，空格和非 ASCII 字符应使用 URL 编码。
- `lastModifiedTime` 可选，传入内容的真实修改时间即可。
- 只返回公开可访问的规范链接，不要包含草稿、非公开、已删除或重定向页面。
- 不需要返回 `priority` 或 `changefreq`。
- 返回 `Flux` 即可，sitemap 插件会按最终 URL 全局去重，并负责分片：单个来源的读取超时为 10 秒，单个子 sitemap 最多包含 50,000 个 URL 且不超过 50MB，超过限制会自动拆分为 `{name}-1.xml`、`{name}-2.xml` 等。
- 某个来源超时或报错时会跳过该来源并记录警告，不影响其他来源生成。

### 步骤 3：声明扩展

在 `src/main/resources/extensions` 目录下声明 `ExtensionDefinition`：

```yaml
apiVersion: plugin.halo.run/v1alpha1
kind: ExtensionDefinition
metadata:
  name: moments-sitemap-source
spec:
  className: run.halo.moments.MomentsSitemapSource
  extensionPointName: sitemap-source
  displayName: "瞬间"
  description: "将公开的瞬间页面添加到站点地图"
```

### 步骤 4：按条件注册 Bean

使用 `@ConditionalOnClass` 确保 sitemap 插件未安装时，消费方插件仍可正常加载。`@ConditionalOnClass` 只支持通过 `name` 指定类名：

```java
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnClass(name = "run.halo.sitemap.SitemapSource")
public class MomentsSitemapConfiguration {

    @Bean
    public MomentsSitemapSource momentsSitemapSource() {
        return new MomentsSitemapSource();
    }
}
```

实际实现中可以在 `MomentsSitemapSource` 中注入 `ReactiveExtensionClient` 等依赖查询自己的内容数据。

### 步骤 5：声明可选插件依赖

在 `plugin.yaml` 中将 sitemap 插件声明为可选依赖：

```yaml
spec:
  pluginDependencies:
    "PluginSitemap?": ">=1.4.0 & <2.0.0"
```

当 sitemap 插件存在且版本满足要求时，消费方插件提供的 `SitemapSource` 会被自动发现；sitemap 插件不存在时，消费方插件不会受到影响。

`pluginDependencies` 同时用于跨插件的类加载：Halo 会通过依赖的 sitemap 插件类加载器解析 `SitemapSource` 和 `SitemapEntry`。缺少该声明时，即使编译通过，运行时也可能找不到 API 类或出现接口类型不一致。

使用 Halo Gradle 插件构建时，`@Configuration`、`@Component` 等组件会自动写入 `META-INF/plugin-components.idx`；如果自行打包，需要确保配置类包含在该索引中，否则 Spring 上下文不会注册对应的 `SitemapSource` Bean。

## 禁用某个来源

每个 `ExtensionDefinition` 的 `metadata.name` 都是来源的稳定标识。Halo 的扩展点启用配置（`extensionPointEnabled`）中可以为 `sitemap-source` 维护启用的 `ExtensionDefinition` 名称列表；未出现在列表中的来源不会生成子 sitemap。例如禁用 `moment-sitemap-source` 后，`/sitemap.xml` 中不再出现 `/sitemaps/moments-1.xml`。

## Sitemap 输出结构

- `/sitemap.xml`：站点地图索引（`sitemapindex`），列出所有子 sitemap。
- `/sitemaps/{name}-{page}.xml`：按数据源和分页拆分的子 sitemap（`urlset`），每页最多 50,000 个 URL、50MB。
- `robots.txt`：仍然只声明 `/sitemap.xml`，搜索引擎会通过索引发现所有子 sitemap。

单个数据源超过 50,000 个 URL 时会自动分页，例如 `/sitemaps/posts-1.xml`、`/sitemaps/posts-2.xml`。单个数据源超时（10 秒）或出错时会跳过该数据源并记录警告，不影响其他数据源生成。
