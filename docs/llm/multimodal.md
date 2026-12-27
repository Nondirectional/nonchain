# 多模态输入与流式输出

使用 `nonchain-model` 的 `Message.user` 保留文字和图片的原始顺序。对图片输入声明 `IMAGES`，需要增量时另声明 `STREAMING`。和纯文本请求一样，按部署实际支持的能力配置模型。

## 构造输入

下面的类使用示例域名构造图片引用，不下载资源。

```java
import io.github.nondirectional.nonchain.model.*;
import java.net.URI;

public final class ImageQuestion {
    public static void main(String[] args) {
        var input = Message.user(new TextPart("这是什么颜色？"),
                new ImageUrlPart(URI.create("https://example.org/sample.png")));
        System.out.println(input.role() + " " + input.parts().size());
    }
}
```

输出为 `USER 2`。`ImageUrlPart` 要求带主机的 HTTP 或 HTTPS 地址，禁止在地址中加入用户名或密码。模型服务需要有权访问原图。应用还要核实内容归属、链接有效期和向该服务发送图片的许可。

已有 PNG 字节时可用 `ImagePart.of("image/png", png)` 替代 URL 部分。字节数组会被复制。图像只允许放在用户角色中。消息的 `text()` 只拼接文字，转存历史时保留完整的 `parts()`。

## 验证增量与中断

```sh
bash examples/quickstarts/run.sh 02
```

[ImageStream](../../examples/quickstarts/model/src/main/java/io/github/nondirectional/nonchain/examples/model/ImageStream.java)使用本地蓝色图片。成功调用依次给出“蓝”和“色”，最终响应含“蓝色”和用量。中断场景只有首段，应用保留已展示文字并明确报告中断。不要为缺少的终态或用量填造数据。
