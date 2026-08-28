# 以 ubuntu 22.04 为基础（走镜像加速器，几分钟内即可拉取构建）
FROM ubuntu:22.04

# 替换为国内 apt 源，加速系统包安装
RUN sed -i 's@//archive.ubuntu.com@//mirrors.aliyun.com@g; s@//security.ubuntu.com@//mirrors.aliyun.com@g' /etc/apt/sources.list

# 通用 shell/系统命令 + 网络工具 + 代码执行运行时
RUN apt-get update && apt-get install -y --no-install-recommends \
    curl wget git jq vim zip unzip \
    python3 python3-pip \
    openjdk-17-jdk gcc g++ make \
    && rm -rf /var/lib/apt/lists/*

# 升级 Node 到 20（Playwright 需要 >=20），从国内镜像（npmmirror）下载二进制
RUN curl -fsSL https://npmmirror.com/mirrors/node/v20.18.0/node-v20.18.0-linux-x64.tar.xz -o /tmp/node.tar.xz \
    && tar -xJf /tmp/node.tar.xz -C /usr/local --strip-components=1 \
    && rm /tmp/node.tar.xz \
    && node -v && npm -v

# 浏览器自动化：Playwright + Chromium
# 使用 npm 国内镜像（npmmirror）安装 playwright，并从国内镜像下载 Chromium，避开慢速官方源
RUN npm config set registry https://registry.npmmirror.com \
    && npm install -g playwright \
    && PLAYWRIGHT_DOWNLOAD_HOST=https://npmmirror.com/mirrors/playwright npx playwright install chromium \
    && npx playwright install-deps chromium

# 工作目录
WORKDIR /workspace