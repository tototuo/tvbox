# TVBox 扩展解析与辅助服务部署说明

本文档说明如何将 `platform_live_server` 部署到局域网 Linux / macOS 主机或 Docker 容器。服务端仅负责接口解析、短时缓存与辅助功能，视频流始终由 TVBox 直接请求平台 CDN。

> B 站（直播 / 登录 / 短视频）、斗鱼、虎牙、快手均已在 TVBox Android 端侧直连，服务端当前仅承载 **抖音**、**小红书**、**网页遥控器** 与 **电视直播源同步**。

## 一、目录结构

将以下文件部署到同一目录（例如 `/opt/tvbox-live-server` 或 `/Users/tuo/Software/tvbox-live-server`）：

```text
platform_live_server/
├─ server.py                 # HTTP 服务入口与路由
├─ network.py                # IPv4 优先连接与 IPv6 回退
├─ platform_common.py        # 统一模型、画质分档与候选线路测速排序
├─ short_video_base.py       # 短视频提供方基类
├─ douyin_resolver.py        # 抖音直播解析
├─ douyin_short_video.py     # 抖音短视频
├─ douyin_sign.py            # 抖音 a_bogus 纯 Python 签名（不依赖 Node.js）
├─ douyin_login.py           # 抖音扫码登录（可选，需 playwright）
├─ xhs_live_resolver.py      # 小红书直播与弹幕桥接（可选，需 Spider_XHS）
├─ xhs_short_video.py        # 小红书短视频（可选，需 Spider_XHS）
├─ tv_remote.py              # /remote 网页遥控器（可选，需 adb-shell + ffmpeg）
├─ tvbox_live_sync.py        # /tvbox/live.txt 电视直播源同步（可选）
├─ bin/scrcpy-server-v2.7    # 遥控器 15fps 实时画面推流用
├─ remote_icons/             # 遥控器应用图标
├─ config.example.json       # 服务端功能开关示例（复制为 config.json）
├─ live_sync.example.json    # 直播源同步配置示例（复制为 live_sync.json）
└─ requirements.txt          # Python 依赖
```

运行时生成的 `config.json`、`live_sync.json`、`douyin_cookie.txt`、`xhs_cookie.txt`、`data/` 均属于本机私密状态，已加入 `.gitignore`，不要提交到仓库。

## 二、运行要求

- **基础必需**：Python 3.11+、`requests`（见 `requirements.txt`）。核心服务与抖音解析均为纯 Python，**不依赖 Node.js**。
- **可选能力依赖**：
  - **小红书（直播 / 短视频）**：本机部署第三方 `Spider_XHS` 并安装 Node.js（供其 `PyExecJS` 执行签名 JS）。
  - **抖音扫码登录**：`pip install playwright && playwright install chromium`。
  - **手机遥控器**：`pip install adb-shell`，系统安装 `ffmpeg`（画面预览用），并在 `config.json` 中设置 `{"remote": {"enabled": true}}`。
  - **电视直播源同步**：复制 `live_sync.example.json` 为 `live_sync.json` 并按需修改。

## 三、本机 Python 虚拟环境部署（推荐）

```bash
cd /opt/tvbox-live-server
python3 -m venv .venv
.venv/bin/pip install --upgrade pip
.venv/bin/pip install -r requirements.txt

# 按需安装可选依赖
# .venv/bin/pip install adb-shell playwright
# .venv/bin/playwright install chromium
```

启动测试：

```bash
.venv/bin/python server.py --host 0.0.0.0 --port 8868 --cache-seconds 30 --timeout 10
```

### Linux systemd 常驻示例

`/etc/systemd/system/tvbox-platform-live.service`：

```ini
[Unit]
Description=TVBox Platform Live Server
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
WorkingDirectory=/opt/tvbox-live-server
EnvironmentFile=-/etc/tvbox-platform-live.env
ExecStart=/opt/tvbox-live-server/.venv/bin/python server.py --host 0.0.0.0 --port 8868 --cache-seconds 30 --timeout 10
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now tvbox-platform-live
sudo systemctl status tvbox-platform-live
```

## 四、Docker 部署（仅需核心服务与抖音时）

若仅使用核心服务与抖音解析，无需 Node.js，直接使用官方 Python 镜像即可：

```dockerfile
FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1

WORKDIR /app
COPY requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt

COPY . ./
EXPOSE 8868

CMD ["python", "server.py", "--host", "0.0.0.0", "--port", "8868", "--cache-seconds", "30", "--timeout", "10"]
```

```bash
docker build -t tvbox-live-server .
docker run -d --name tvbox-live-server --restart unless-stopped -p 8868:8868 tvbox-live-server
```

## 五、常用环境变量

| 变量 | 说明 |
| --- | --- |
| `TVBOX_ALLOW_IPV6=1` | 禁用默认 IPv4 优先策略，改用系统默认解析顺序 |
| `TVBOX_PLATFORM_LIVE_DOUYIN_COOKIE` | 抖音 Cookie 兜底（扫码登录生成的 `douyin_cookie.txt` 优先） |
| `TVBOX_REMOTE_ENABLED=1` | 强制开启 `/remote` 遥控器（覆盖 `config.json`） |
| `TVBOX_REMOTE_SUBNET=192.168.1` | 遥控器局域网自动扫描电视 ADB 端口的网段 |

## 六、验证与排查

```bash
# 1. 健康检查
curl -sS http://127.0.0.1:8868/health

# 2. 查看服务端暴露的平台（应返回 douyin、xhs）
curl -sS http://127.0.0.1:8868/v1/live/sites

# 3. 验证抖音纯 Python 签名与单元测试
cd /opt/tvbox-live-server
.venv/bin/python -m unittest discover -s . -p 'test_*.py' -v
```

- **遥控器无法连电视**：Android TV 同一时间仅允许一个 ADB 客户端连接，请先确认其他电脑未保持 `adb connect <电视IP>:5555`。
- **小红书提示未安装 Spider_XHS**：确认 `Spider_XHS` 已部署在同级或指定目录，且环境中可执行 `node --version`。
- **公网安全**：请仅在局域网或 VPN 内访问，不要在无认证无 HTTPS 的情况下直接暴露到公网。
