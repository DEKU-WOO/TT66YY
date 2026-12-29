# 更新日志（RELEASE NOTES）

## 2026-12-29（v0.2.54-r54）

- **多图内存与图床加载优化**（`[TT66YY-01]`）：
  - 在 `TT66YYApplication` 覆写 `onTrimMemory`，当系统进入低内存或后台回收（`level >= TRIM_MEMORY_RUNNING_LOW`）时异步清理 Coil 内存缓存，降低多图连刷时的后台被杀与 OOM 风险；
  - 列表/预览网格缩略图 Coil 兜底解码限制长边上限为 `512px`（搭配 `Scale.FIT` 与 `Precision.INEXACT`），帖子详情页大图保持原图解码不变；
  - 图床防盗链拦截器补齐 `Sec-Fetch-Dest: image`、`Sec-Fetch-Mode: no-cors`、`Sec-Fetch-Site: cross-site` 请求头，提升外链图床兼容性。
- **幂等 GET 瞬断轻量重试**（`[TT66YY-02]`）：
  - 在纯 OkHttp 层新增幂等 `GET` 瞬断退避重试拦截器，遇到连接重置/解析/超时等瞬时网络异常时经 `200~300ms` 随机抖动仅重试 1 次；
  - 严格排除登录 POST、搜索 POST、BT 取种 POST、独立 `WebDavClient`、自建反代更新器及动态镜像测速（`pingDomain`）。
- **版内搜索分级返回保护**（`[TT66YY-03]`）：
  - 在版内搜索 Tab 已有搜索结果（或正在搜索）时，首次系统返回先清空关键词并重置搜索结果，通过 `DreamyToast` 轻提示引导，再按一次才平滑切回同版块列表页。
