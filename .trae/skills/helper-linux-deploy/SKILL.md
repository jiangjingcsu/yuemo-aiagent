---
name: "helper-linux-deploy"
description: "使用 Docker Compose 在 Linux 服务器上部署和配置服务（Nginx/MySQL/Redis/Elasticsearch/RocketMQ/Nacos/MongoDB/MinIO/Milvus/GitLab/GitLab Runner/SearXNG）。当用户要求部署服务、安装配置环境或使用 Docker 部署应用时调用此技能。项目级 Skill。"
origin: helper
---

# Linux 服务器 Docker Compose 部署

通过 SSH 连接 Linux 服务器，使用 Docker Compose 部署和管理各类服务。支持**单独安装**或**全部安装**。

## 服务器配置

多服务器架构，各服务器职责如下：

```yaml
# 测试环境服务器（运行中间件 + 应用）
TEST_SERVER_IP: <TEST_SERVER_IP>
TEST_SERVER_USER: root
TEST_SERVER_PASSWORD: <your-password>

# GitLab 服务器
GITLAB_SERVER_IP: <GITLAB_SERVER_IP>
GITLAB_SERVER_USER: root
GITLAB_SERVER_PASSWORD: <your-password>

# GitLab Runner 服务器
RUNNER_SERVER_IP: <RUNNER_SERVER_IP>
RUNNER_SERVER_USER: root
RUNNER_SERVER_PASSWORD: <your-password>

# 中间件服务器（运行 MySQL/Redis/Nacos 等中间件）
SERVER_IP: <SERVER_IP>
SSH_USER: root
SSH_PASSWORD: <your-password>
INSTALL_DIR: /opt/software
```

### 服务器与服务映射

| 服务器 IP | 用途 | 部署的服务 |
|-----------|------|-----------|
| <TEST_SERVER_IP> | 测试环境 | 应用部署目标 |
| <GITLAB_SERVER_IP> | GitLab | GitLab CE |
| <RUNNER_SERVER_IP> | CI/CD Runner | GitLab Runner |
| <SERVER_IP> | 中间件 | MySQL, Redis, ES, RocketMQ, Nacos, MongoDB, MinIO, Milvus, Nginx, SearXNG |

## 服务密码配置

```yaml
MYSQL_ROOT_PASSWORD: <your-password>
MYSQL_DATABASE: yuemo_mallv8
MYSQL_USER: yuemo
MYSQL_PASSWORD: <your-password>
REDIS_PASSWORD: <your-password>
MONGO_USERNAME: admin
MONGO_PASSWORD: <your-password>
NACOS_USERNAME: nacos
NACOS_PASSWORD: nacos
NACOS_AUTH_TOKEN: <your-nacos-auth-token>
NACOS_AUTH_IDENTITY_VALUE: security
ELASTIC_PASSWORD: <your-password>
MINIO_ROOT_USER: admin
MINIO_ROOT_PASSWORD: <your-password>
GITLAB_ROOT_PASSWORD: <your-password>
# SearXNG 密钥（用于会话加密，生成命令：openssl rand -hex 32）
SEARXNG_SECRET_KEY: searxng-secret-key-change-me-in-production
```

## SSH/SCP 命令速记

执行部署时，将以下变量替换为上方 `服务器配置` 中的实际值：

| 速记 | 实际命令 |
|------|----------|
| `${SSH_CMD}` | `ssh ${SSH_USER}@${SERVER_IP}` |
| `${SCP_CMD}` | `scp` |

## 模板文件结构

所有配置文件和 docker-compose.yml 均以模板形式存放在 skill 目录下，模板中使用 `${变量}` 占位符。部署时**读取模板 → 在内存中替换变量为实际值 → 通过 SSH 写入服务器**。

```
.trae/skills/helper-linux-deploy/
├── SKILL.md                              # 本文档（配置源 + 部署指引）
├── nginx/
│   ├── docker-compose.yml                # 含 ${变量} 占位符
│   └── conf/
│       └── default.conf                  # nginx 配置模板（静态，无需替换）
├── mysql/
│   ├── docker-compose.yml                # 含 ${变量} 占位符
│   └── conf/
│       └── my.cnf                        # MySQL 配置模板（静态，无需替换）
├── redis/
│   ├── docker-compose.yml                # 含 ${变量} 占位符
│   └── conf/
│       └── redis.conf                    # Redis 配置模板（含 ${REDIS_PASSWORD}）
├── elasticsearch/
│   ├── docker-compose.yml                # 含 ${变量} 占位符
│   └── config/
│       └── elasticsearch.yml             # ES 配置模板（静态，无需替换）
├── rocketmq/
│   ├── docker-compose.yml
│   └── broker/
│       └── conf/
│           └── broker.conf               # Broker 配置模板（静态，无需替换）
├── nacos/
│   └── docker-compose.yml                # 含 ${变量} 占位符
├── mongodb/
│   └── docker-compose.yml                # 含 ${变量} 占位符
├── minio/
│   └── docker-compose.yml                # 含 ${变量} 占位符
├── milvus/
│   └── docker-compose.yml                # Milvus 向量数据库（含 etcd + minio 依赖）
├── gitlab/
│   └── docker-compose.yml                # 含 ${变量} 占位符
├── gitlab-runner/
│   ├── docker-compose.yml                # GitLab Runner Docker Compose
│   └── config/
│       └── config.toml                   # Runner 配置（含 token、executor）
└── searxng/
    ├── docker-compose.yml                # 含 ${SERVER_IP}、${SEARXNG_SECRET_KEY} 占位符
    └── core-config/
        └── settings.yml                  # SearXNG 配置模板（含 ${SEARXNG_SECRET_KEY}）
```

## 部署规则

1. 执行部署命令前，**必须先读取上方配置**，获取所有变量的实际值
2. 部署流程：**读取模板文件 → 在内存中替换 ${变量} 为实际值 → 通过 SSH 写入服务器**
3. 所有文件（docker-compose.yml、配置文件）统一通过 SSH `cat > file << EOF` 写入，变量已在内存中替换为实际值
4. 所有服务器已配置 SSH 免密登录，直接使用 `ssh root@<IP>` 即可
5. 修改配置只需改上方 `服务器配置` 和 `服务密码配置` 两处
6. 所有服务器的安装目录统一为 `/opt/software`

## 服务器目录结构

每个服务在 `${INSTALL_DIR}` 下有独立的目录和子目录：

```
/opt/software/
├── nginx/
│   ├── conf/           # nginx 配置文件
│   └── logs/           # nginx 日志
├── mysql/
│   ├── conf/           # mysql 配置文件
│   ├── data/           # mysql 数据
│   └── logs/           # mysql 日志
├── redis/
│   ├── conf/           # redis 配置文件
│   ├── data/           # redis 数据
│   └── logs/           # redis 日志
├── elasticsearch/
│   ├── config/         # es 配置文件
│   └── data/           # es 数据
├── rocketmq/
│   ├── namesrv/
│   │   ├── logs/
│   │   └── store/
│   └── broker/
│       ├── conf/       # broker 配置文件
│       ├── logs/
│       └── store/
├── nacos/
│   ├── data/
│   └── logs/
├── mongodb/
│   └── data/
├── minio/
│   ├── data/
│   └── config/
├── milvus/
│   └── data/
│       ├── etcd/       # Milvus 元数据存储
│       ├── minio/      # Milvus 对象存储（内部）
│       └── milvus/     # Milvus 主数据
└── gitlab/
    ├── config/
    ├── data/
    └── logs/
└── gitlab-runner/
    └── config/        # Runner 配置文件
└── searxng/
    ├── core-config/   # SearXNG 配置文件（settings.yml）
    └── data/          # SearXNG 缓存数据（faviconcache.db 等，由 docker volume 管理）
```

## 前置要求（仅需执行一次）

### 配置 SSH 免密登录（本机）

本机已配置 SSH 密钥认证，可免密登录所有服务器：

```bash
# 验证免密登录
ssh root@<TEST_SERVER_IP> "echo OK"   # 测试环境
ssh root@<GITLAB_SERVER_IP> "echo OK"   # GitLab
ssh root@<RUNNER_SERVER_IP> "echo OK"   # Runner
ssh root@<SERVER_IP> "echo OK"   # 中间件
```

如需重新配置，将本机公钥（`~/.ssh/id_rsa.pub`）添加到各服务器的 `~/.ssh/authorized_keys`。

### 创建 Docker 网络（每台服务器）

```bash
ssh root@<GITLAB_SERVER_IP> "docker network create app-network"
ssh root@<RUNNER_SERVER_IP> "docker network create app-network"
ssh root@<SERVER_IP> "docker network create app-network"
```

## 独立安装服务

> **通用步骤**：读取模板文件 → 替换 ${变量} → 通过 SSH 写入服务器 → 启动

### 安装 Nginx

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/nginx/{conf,logs}"

# 2. 读取 nginx/docker-compose.yml，替换变量后通过 SSH 写入
# 3. 读取 nginx/conf/default.conf，通过 SSH 写入

# 4. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nginx && docker compose up -d"
```

### 安装 MySQL

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/mysql/{conf,data,logs}"

# 2. 读取 mysql/docker-compose.yml，替换变量后通过 SSH 写入
# 3. 读取 mysql/conf/my.cnf，通过 SSH 写入

# 4. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/mysql && docker compose up -d"
```

### 安装 Redis

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/redis/{conf,data,logs}"

# 2. 读取 redis/docker-compose.yml，替换变量后通过 SSH 写入
# 3. 读取 redis/conf/redis.conf，替换 ${REDIS_PASSWORD} 后通过 SSH 写入

# 4. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/redis && docker compose up -d"
```

### 安装 Elasticsearch

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/elasticsearch/{config,data}"

# 2. 设置目录权限（ES 容器以 UID 1000 运行）
ssh ${SSH_USER}@${SERVER_IP} "chown -R 1000:1000 ${INSTALL_DIR}/elasticsearch/data"

# 3. 读取 elasticsearch/docker-compose.yml，替换变量后通过 SSH 写入
# 4. 读取 elasticsearch/config/elasticsearch.yml，通过 SSH 写入

# 5. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/elasticsearch && docker compose up -d"
```

### 安装 RocketMQ

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/rocketmq/{namesrv/{logs,store},broker/{conf,logs,store}}"

# 2. 读取 rocketmq/docker-compose.yml，通过 SSH 写入
# 3. 读取 rocketmq/broker/conf/broker.conf，通过 SSH 写入

# 4. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/rocketmq && docker compose up -d"
```

### 安装 Nacos

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/nacos/{data,logs}"

# 2. 读取 nacos/docker-compose.yml，替换变量后通过 SSH 写入

# 3. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nacos && docker compose up -d"
```

> Nacos 依赖 MySQL，请确保 MySQL 已安装并运行。

### 安装 MongoDB

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/mongodb/data"

# 2. 读取 mongodb/docker-compose.yml，替换变量后通过 SSH 写入

# 3. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/mongodb && docker compose up -d"
```

### 安装 MinIO

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/minio/{data,config}"

# 2. 读取 minio/docker-compose.yml，替换变量后通过 SSH 写入
#    注意：docker-compose.yml 包含 minio-init 初始化容器，
#    会在 MinIO 启动后自动设置 yuemo-mall bucket 为公开读取策略

# 3. 启动（minio-init 容器执行完自动退出）
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/minio && docker compose up -d"
```

> MinIO 启动后，`minio-init` 容器会自动执行 `mc anonymous set download` 设置 `yuemo-mall` bucket 为公开读取。
> 若需手动设置，可执行：`docker exec minio mc anonymous set download local/yuemo-mall`

### 安装 Milvus

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/milvus/data/{etcd,minio,milvus}"

# 2. 读取 milvus/docker-compose.yml，通过 SSH 写入
#    注意：Milvus 自带独立的 etcd 和 minio 容器，不暴露端口以避免与项目已有服务冲突

# 3. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/milvus && docker compose up -d"
```

> Milvus 首次启动需要初始化（约 1-2 分钟），可通过 `http://${SERVER_IP}:9091/webui/` 访问 Milvus WebUI。
> Milvus 自带的 minio 容器（milvus-minio）不暴露端口，仅内部网络访问，与项目已有的 MinIO 服务互不冲突。

### 安装 SearXNG

SearXNG 是一个隐私保护的元搜索引擎，可聚合 Google/Bing/DuckDuckGo 等搜索结果，支持 JSON API 供程序化调用。使用 `searxng/searxng:latest` 镜像（自动跟踪 master 分支最新构建，实际版本号格式如 `2026.6.19-93f66bfb4`）。

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/searxng/core-config"

# 2. 读取 searxng/docker-compose.yml，替换 ${SERVER_IP} 后通过 SSH 写入
# 3. 读取 searxng/core-config/settings.yml，替换 ${SEARXNG_SECRET_KEY} 后通过 SSH 写入

# 4. 启动（含 Valkey 缓存容器）
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/searxng && docker compose up -d"

# 5. 验证访问
curl -I http://${SERVER_IP}:8888/
```

> SearXNG 首次启动时会从镜像内置默认配置初始化 `core-config/settings.yml`，若已通过模板写入则使用模板配置。
> Valkey 容器（searxng-valkey）不暴露端口，仅 SearXNG 内部网络访问，与项目已有的 Redis 服务互不冲突。
> 访问 JSON API：`curl 'http://${SERVER_IP}:8888/search?q=test&format=json'`

### 安装 GitLab

```bash
# 1. 创建目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p ${INSTALL_DIR}/gitlab/{config,data,logs}"

# 2. 读取 gitlab/docker-compose.yml，替换变量后通过 SSH 写入

# 3. 启动
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/gitlab && docker compose up -d"
```

> GitLab 首次启动较慢（约 5-10 分钟），请耐心等待。

### 安装 GitLab Runner

GitLab Runner 部署在 **<RUNNER_SERVER_IP>** 服务器上，通过 Docker 容器运行。Runner 版本需与 GitLab 版本匹配（GitLab 18.9.2 → Runner 18.11.3，Runner 版本应 >= GitLab 版本）。

```bash
# 1. 在 Runner 服务器上创建目录
ssh ${RUNNER_SERVER_USER}@${RUNNER_SERVER_IP} "mkdir -p ${INSTALL_DIR}/gitlab-runner/config"

# 2. 创建 Docker 网络
ssh ${RUNNER_SERVER_USER}@${RUNNER_SERVER_IP} "docker network create app-network"

# 3. 读取 gitlab-runner/docker-compose.yml，通过 SCP 写入 Runner 服务器
# 4. 读取 gitlab-runner/config/config.toml，通过 SCP 写入 Runner 服务器

# 5. 启动
ssh ${RUNNER_SERVER_USER}@${RUNNER_SERVER_IP} "cd ${INSTALL_DIR}/gitlab-runner && docker compose up -d"

# 6. 验证
ssh ${RUNNER_SERVER_USER}@${RUNNER_SERVER_IP} "docker exec gitlab-runner gitlab-runner verify"
```

#### 注册新 Runner（如需重新注册）

```bash
# 1. 在 GitLab 服务器上创建 API Token
ssh ${GITLAB_SERVER_USER}@${GITLAB_SERVER_IP} "docker exec gitlab gitlab-rails runner /tmp/create_token.rb"
# create_token.rb 内容：
#   user = User.find_by_username('root')
#   token = PersonalAccessToken.create!(user: user, name: 'runner-setup', scopes: [:api, :create_runner], expires_at: 365.days.from_now)
#   puts token.token

# 2. 通过 API 注册 Runner，获取认证 token
curl --request POST --header "PRIVATE-TOKEN: <api-token>" --header "Content-Type: application/json" --data '{"runner_type": "instance_type", "description": "yuemo-runner-108", "paused": false, "run_untagged": true, "tag_list": ["yuemo", "docker", "shell"]}' http://${GITLAB_SERVER_IP}:8929/api/v4/user/runners

# 3. 将返回的 token 写入 config.toml 的 [[runners]] 段
```

## 全部安装

```bash
# 1. 创建所有目录
ssh ${SSH_USER}@${SERVER_IP} "mkdir -p \
  ${INSTALL_DIR}/nginx/{conf,logs} \
  ${INSTALL_DIR}/mysql/{conf,data,logs} \
  ${INSTALL_DIR}/redis/{conf,data,logs} \
  ${INSTALL_DIR}/elasticsearch/{config,data} \
  ${INSTALL_DIR}/rocketmq/{namesrv/{logs,store},broker/{conf,logs,store}} \
  ${INSTALL_DIR}/nacos/{data,logs} \
  ${INSTALL_DIR}/mongodb/data \
  ${INSTALL_DIR}/minio/{data,config} \
  ${INSTALL_DIR}/milvus/data/{etcd,minio,milvus} \
  ${INSTALL_DIR}/gitlab/{config,data,logs} \
  ${INSTALL_DIR}/searxng/core-config"

# 2. 设置 Elasticsearch 目录权限
ssh ${SSH_USER}@${SERVER_IP} "chown -R 1000:1000 ${INSTALL_DIR}/elasticsearch/data"

# 3. 读取所有模板文件，替换变量后通过 SSH 写入服务器
#    - nginx/docker-compose.yml, nginx/conf/default.conf
#    - mysql/docker-compose.yml, mysql/conf/my.cnf
#    - redis/docker-compose.yml, redis/conf/redis.conf
#    - elasticsearch/docker-compose.yml, elasticsearch/config/elasticsearch.yml
#    - rocketmq/docker-compose.yml, rocketmq/broker/conf/broker.conf
#    - nacos/docker-compose.yml
#    - mongodb/docker-compose.yml
#    - minio/docker-compose.yml
#    - milvus/docker-compose.yml
#    - gitlab/docker-compose.yml
#    - searxng/docker-compose.yml, searxng/core-config/settings.yml

# 4. 按依赖顺序启动服务
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/mysql && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/redis && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/elasticsearch && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/rocketmq && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nacos && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/mongodb && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/minio && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/milvus && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/gitlab && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/searxng && docker compose up -d"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nginx && docker compose up -d"
```

## 服务管理

### 查看所有服务状态

```bash
ssh ${SSH_USER}@${SERVER_IP} "docker compose ls"
```

### 查看单个服务日志

```bash
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nginx && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/mysql && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/redis && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/elasticsearch && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/rocketmq && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nacos && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/mongodb && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/minio && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/milvus && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/gitlab && docker compose logs -f"
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/searxng && docker compose logs -f"
```

### 重启单个服务

```bash
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nginx && docker compose restart"
```

### 停止单个服务

```bash
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nginx && docker compose down"
```

### 更新单个服务

```bash
ssh ${SSH_USER}@${SERVER_IP} "cd ${INSTALL_DIR}/nginx && docker compose pull && docker compose up -d"
```

## 端口检查

```bash
ssh ${SSH_USER}@${SERVER_IP} "netstat -tlnp | grep -E ':(80|443|3306|6379|9000|9001|8929|2424|9200|27017|8848|8080|9876|10911|19530|9091|8888)'"
```

## 防火墙配置

```bash
ssh ${SSH_USER}@${SERVER_IP} "ufw allow 80/tcp && ufw allow 443/tcp && ufw allow 8080/tcp && ufw allow 8848/tcp && ufw allow 27017/tcp && ufw allow 9000/tcp && ufw allow 9001/tcp && ufw allow 8929/tcp && ufw allow 2424/tcp && ufw allow 19530/tcp && ufw allow 9091/tcp && ufw allow 8888/tcp"
ssh ${SSH_USER}@${SERVER_IP} "ufw allow from 192.168.0.0/16 to any port 3306 && ufw allow from 192.168.0.0/16 to any port 6379 && ufw allow from 192.168.0.0/16 to any port 9876 && ufw allow from 192.168.0.0/16 to any port 10911 && ufw allow from 192.168.0.0/16 to any port 8848 && ufw allow from 192.168.0.0/16 to any port 19530"
```

## 故障排查

```bash
ssh ${SSH_USER}@${SERVER_IP} "docker compose logs nginx --tail=100"
ssh ${SSH_USER}@${SERVER_IP} "docker exec -it nginx sh"
ssh ${SSH_USER}@${SERVER_IP} "docker network ls"
ssh ${SSH_USER}@${SERVER_IP} "docker network inspect app-network"
ssh ${SSH_USER}@${SERVER_IP} "df -h"
ssh ${SSH_USER}@${SERVER_IP} "docker system df"
```

## 服务版本

| 服务 | 版本 | 端口 |
|------|------|------|
| Nginx | 1.28.3 | 80, 443 |
| MySQL | 8.0.46 | 3306 |
| Redis | 7.0.15 | 6379 |
| Elasticsearch | 8.17.4 | 9200, 9300 |
| RocketMQ | 5.1.4 | 9876, 10909, 10911, 10912 |
| RocketMQ Dashboard | 2.0.0 | 8180 |
| Nacos | v3.2.2 | 8848 (API), 9848 (gRPC), 8080 (Console) |
| MongoDB | 7.0.15 | 27017 |
| MinIO | RELEASE.2025-04-22 | 9000 (API), 9001 (Console) |
| Milvus | v2.6.18 | 19530 (gRPC), 9091 (WebUI) |
| GitLab | 18.9.2-ce.0 | 8929 (HTTP), 2424 (SSH) |
| GitLab Runner | v18.11.3 | Docker 容器运行 |
| SearXNG | latest（跟踪 master，构建号如 2026.6.19-93f66bfb4） | 8888 |
| Valkey | 9-alpine | 内部网络（不暴露） |

## 服务依赖关系

```
MySQL (必须先安装)
    ↓
Nacos (依赖 MySQL)

Redis (独立)
Elasticsearch (独立)
RocketMQ (独立)
MongoDB (独立)
MinIO (独立)
Milvus (独立，自带 etcd + minio 依赖)
GitLab (独立，部署在 <GITLAB_SERVER_IP>)
GitLab Runner (依赖 GitLab，部署在 <RUNNER_SERVER_IP>)
SearXNG (独立，自带 Valkey 缓存依赖)
Nginx (独立，作为反向代理)
```
