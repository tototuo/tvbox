# TVBox 扩展解析与辅助服务

本服务运行在局域网主机（如 Mac mini / Linux 服务器）上，为 TVBox Fork 提供端侧不便直接处理的扩展能力。视频流仍由电视端直接连接平台 CDN，本服务不转发视频流量。

> **端侧直连说明**：B 站（直播 / 扫码登录 / 短视频）、斗鱼、虎牙、快手均已全量迁移到 Android 端侧解析，不再依赖本服务。

## 功能组成

| 模块 | 文件 | 说明 |
| --- | --- | --- |
| 核心服务 | `server.py`、`network.py`、`platform_common.py`、`short_video_base.py` | HTTP 入口、IPv4 优先连接、线路测速与排序、短视频基类 |
| 抖音 | `douyin_resolver.py`、`douyin_short_video.py`、`douyin_sign.py`、`douyin_login.py` | 抖音直播、短视频、纯 Python `a_bogus` 签名、Playwright 扫码登录 |
| 小红书 | `xhs_live_resolver.py`、`xhs_short_video.py` | 小红书直播、弹幕桥接与短视频（依赖外部 `Spider_XHS`） |
| 手机遥控器 | `tv_remote.py`、`bin/scrcpy-server-v2.7`、`remote_icons/` | `/remote` 网页遥控器与 15fps 实时画面预览（默认关闭） |
| 直播源同步 | `tvbox_live_sync.py`、`live_sync.example.json` | 定时拉取并测速过滤电视直播源，提供 `/tvbox/live.txt` |

## 运行要求

- **必需**：Python 3.11+、`requests`（见 `requirements.txt`）。核心服务与抖音解析均为纯 Python，**不依赖 Node.js**。
- **可选依赖**（按需安装）：
  - **小红书**：外部 `Spider_XHS` 目录 + Node.js（供 `Spider_XHS` 的 `PyExecJS` 执行签名 JS）。
  - **抖音扫码登录**：`playwright` + `playwright install chromium`。
  - **手机遥控器**：`adb-shell`，以及本机 `ffmpeg`（画面预览用），并在 `config.json` 中设置 `{"remote": {"enabled": true}}`。

## 启动

```bash
cd platform_live_server
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python server.py --host 0.0.0.0 --port 8868 --cache-seconds 30 --timeout 10
```

在 TVBox 设置中填写局域网服务地址（不要填 `127.0.0.1`），例如：`http://192.168.1.3:8868`。

完整部署说明（Docker / systemd / launchd / 排查）见 [DEPLOYMENT.md](DEPLOYMENT.md)。

## 主要接口

| 接口 | 说明 |
| --- | --- |
| `GET /health` | 服务健康检查与版本 |
| `GET /v1/live/sites` | 服务端提供的直播平台列表（`douyin`、`xhs`） |
| `GET /v1/live/categories?site=douyin\|xhs` | 指定平台的一级、二级分类树 |
| `GET /v1/live/rooms?site=douyin&categoryId=...&page=1` | 分类直播间分页 |
| `GET /v1/live/resolve?site=douyin&roomId=...` | 解析最高画质、请求头与测速排序后的候选线路 |
| `GET /v1/live/rooms/status?items=douyin:123,...` | 批量查询直播间开播状态 |
| `GET /v1/douyin/*`、`GET /v1/xhs/*` | 抖音 / 小红书短视频与登录接口 |
| `GET /tvbox/live.txt` | 电视直播源同步输出（配置 `live_sync.json` 后启用） |
| `GET /remote` | 网页电视遥控器（开启 `remote.enabled` 后启用） |

## 可选环境变量

- `TVBOX_PLATFORM_LIVE_DOUYIN_COOKIE`：抖音 Cookie 兜底（扫码登录保存的 `douyin_cookie.txt` 优先）。
- `TVBOX_ALLOW_IPV6=1`：关闭默认 IPv4 优先策略，改用系统默认解析顺序。
- `TVBOX_REMOTE_ENABLED=1`：覆盖 `config.json` 强制开启遥控器。
- `TVBOX_REMOTE_SUBNET=192.168.1`：遥控器自动探测电视 ADB 端口的局域网网段。

## 测试

```bash
cd platform_live_server
python3 -m unittest discover -s . -p 'test_*.py' -v
```
