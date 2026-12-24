# OpenDataWorks

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="frontend/public/opendataworks-icon-dark.svg">
    <img src="frontend/public/opendataworks-icon-light.svg" alt="OpenDataWorks icon" width="180">
  </picture>
</p>

<div align="center">

<p align="center">
  <a href="https://github.com/opendata-lab/opendataworks/stargazers"><img src="https://img.shields.io/github/stars/opendata-lab/opendataworks" alt="Stars Badge"/></a>
  <a href="https://github.com/opendata-lab/opendataworks/network/members"><img src="https://img.shields.io/github/forks/opendata-lab/opendataworks" alt="Forks Badge"/></a>
  <a href="https://github.com/opendata-lab/opendataworks/pulls"><img src="https://img.shields.io/github/issues-pr/opendata-lab/opendataworks" alt="Pull Requests Badge"/></a>
  <a href="https://github.com/opendata-lab/opendataworks/issues"><img src="https://img.shields.io/github/issues/opendata-lab/opendataworks" alt="Issues Badge"/></a>
  <a href="https://github.com/opendata-lab/opendataworks/blob/main/LICENSE"><img src="https://img.shields.io/github/license/opendata-lab/opendataworks" alt="License Badge"/></a>
  <a href="https://github.com/opendata-lab/opendataworks/releases"><img src="https://img.shields.io/github/downloads/opendata-lab/opendataworks/total" alt="Downloads"></a>
  <a href="https://deepwiki.com/opendata-lab/opendataworks"><img src="https://deepwiki.com/badge.svg" alt="Ask DeepWiki"></a>
  <a href="https://opendataworkshq.slack.com/"><img src="https://img.shields.io/badge/Slack-OpenDataWorks-4A154B?logo=slack&logoColor=white" alt="Slack Community"></a>
</p>

**A unified data portal for workflow orchestration, intelligent query, and data lineage visualization.**

[简体中文](README.md) | English

[Website](https://opendataworks.vercel.app/) · [Quick Start](https://opendataworks.vercel.app/guide/quick-start.html) · [Features](https://opendataworks.vercel.app/guide/features.html) · [Architecture](https://opendataworks.vercel.app/architecture/overview.html) · [Configuration](https://opendataworks.vercel.app/guide/configuration.html) · [Contributing](https://opendataworks.vercel.app/guide/contribution.html) · [Slack](https://opendataworkshq.slack.com/)

</div>

---

## Overview

OpenDataWorks is an open-source data platform portal for teams that need one place to manage metadata, orchestrate data workflows, analyze lineage, and ask data questions with natural language.

It brings the core pieces of a modern data platform into a deployable full-stack application: a Java backend, a Vue frontend, an MCP server for agents, and Docker Compose assets for local and production environments.

## Why OpenDataWorks

- **Unified data asset management**: organize table metadata, data domains, business domains, and layered data models.
- **Workflow orchestration**: configure batch and streaming jobs visually, with deep DolphinScheduler integration.
- **Lineage analysis**: parse SQL lineage automatically and explore upstream/downstream relationships in an interactive graph.
- **Intelligent query**: use natural language to generate SQL, execute analysis, and review results from the main portal.
- **Ready to deploy**: run the frontend, backend, and MySQL from the provided Docker Compose setup. The DataAgent behind intelligent query is deployed separately from [opendataagent](https://github.com/opendata-lab/opendataagent).

## Feature Highlights

- Metadata management for ODS, DWD, DIM, DWS, and ADS layers
- Workflow authoring, publishing, scheduling, and execution monitoring
- SQL and Shell task support
- Data lineage visualization with ECharts
- Data Studio with catalog browsing, SQL editing, and table-level metadata context
- Built-in NL2SQL intelligent-query entrypoint
- Runtime logs, execution history, and operational statistics

## Demo

[https://opendataworks-demo.vercel.app](https://opendataworks-demo.vercel.app)

## Screenshots

### Workflow Orchestration

![OpenDataWorks workflow orchestration screen](website/public/readme-workflows.png)

Manage workflow lists, publishing status, and common workflow actions.

### Data Lineage

![OpenDataWorks data lineage screen](website/public/readme-lineage.png)

Explore upstream and downstream table relationships around a selected table.

### Data Studio

![OpenDataWorks Data Studio screen](website/public/readme-datastudio.png)

Browse catalogs, write SQL, and inspect table metadata in one workspace.

## Docker Deployment

### Start the Development Environment

Use the development Docker Compose profile to start the frontend, backend, and MySQL together (DataAgent is deployed separately; see "接入 DataAgent" in the [deployment guide](deploy/README.md)):

```bash
# 1. Prepare configuration
cp deploy/.env.example deploy/.env

# 2. Pull the latest images
docker compose -f deploy/docker-compose.dev.yml pull

# 3. Start services
docker compose -f deploy/docker-compose.dev.yml up -d

# Access points
# Frontend: http://localhost:8081
# Backend: http://localhost:8080/api
# ODW MCP Server: http://localhost:8080/api/mcp
```

### Production and Offline Deployment

See the [deployment guide](deploy/README.md) for production deployment and offline package instructions.

## Quick Start

Follow the [quick start guide](https://opendataworks.vercel.app/guide/quick-start.html) to deploy and run OpenDataWorks locally.

## Roadmap

**Data development**
- [x] SeaTunnel batch sync: MySQL / PostgreSQL ↔ Doris (v1.8.0)
- [x] Task logs in the portal; rerun, rerun from failure and stop (v2.0.0)
- [x] Table-level data quality rules: strong rules block downstream tasks, weak rules alert (v2.2.0)
- [x] Scheduled Doris table backups, restore to a backup point, recover from the recycle bin (v2.2.0)
- [ ] More quality rule templates: row-count change, null rate, uniqueness, value range ([#647](https://github.com/opendata-lab/opendataworks/issues/647))
- [ ] Change impact analysis ([#590](https://github.com/opendata-lab/opendataworks/issues/590))

**Data analysis**
- [x] Project spaces with per-space datasource accounts; queries and natural-language Q&A by space role (v2.0.0)
- [x] Cross-space global search, data catalog, read-only table pages and favorites (v2.0.0–v2.1.0)
- [ ] Per-user authorized natural-language Q&A

See the full roadmap, including what is out of scope, in [docs/handbook/roadmap.md](docs/handbook/roadmap.md) (Chinese). Feedback on priorities is welcome in the [roadmap discussion](https://github.com/opendata-lab/opendataworks/discussions/600).

## Documentation

Full documentation is available at: **https://opendataworks.vercel.app/**

- [Quick Start](https://opendataworks.vercel.app/guide/quick-start.html)
- [Architecture](https://opendataworks.vercel.app/architecture/overview.html)
- [Configuration](https://opendataworks.vercel.app/guide/configuration.html)
- [FAQ](https://opendataworks.vercel.app/guide/faq.html)

## Community

- Join the [OpenDataWorks Slack community](https://opendataworkshq.slack.com/) to discuss usage, deployment, roadmap ideas, and contributions.
- Open a [GitHub Issue](https://github.com/opendata-lab/opendataworks/issues) for bugs, feature requests, or documentation feedback.

## Contributing

Contributions are welcome. Please read the [contribution guide](https://opendataworks.vercel.app/guide/contribution.html) before opening a pull request.

## License

OpenDataWorks is licensed under the [GNU General Public License v3.0 only](LICENSE).

## Star History

[![Star History Chart](https://api.star-history.com/svg?repos=opendata-lab/opendataworks&type=Date)](https://star-history.com/#opendata-lab/opendataworks&Date)

The backend uses Java 17 and Spring Boot 3.5. Build its four modules with the Maven Wrapper, `backend/mvnw -f backend/pom.xml package` (it pins Maven 3.9.11; only JDK 17 via `JAVA_HOME` is needed); run `backend/app/target/opendataworks-app-2.2.0.jar`. MCP is built into `/api/mcp/`. See [local runtime instructions](docs/handbook/backend-runtime.md).
