# Codex Java interoperability

## Overview

This repository provides a small, local-only bridge between the Codex CLI runtime and Java.

It contains two modules:

1. `mcp`: a TypeScript **stdio MCP server** backed by the official `@openai/codex-sdk`.
2. `java-client`: an **async Java MCP client** (Reactor-based) that communicates with the `mcp` server.

Both modules are intended for local development workflows. The Codex SDK launches the Codex CLI
with the permissions of its host process, so only connect trusted local clients.

## Project layout

```text
codex-java-client/
├── java-client/   # Java MCP client (+ installer for the bundled server)
└── mcp/           # TypeScript MCP server
```

For module-specific setup and usage details, see:

- [mcp/README.md](mcp/README.md)
- [java-client/README.md](java-client/README.md)

## Architecture

At runtime the pieces fit together like this:

```text
Java app (CodexClient)
  └─ stdio ─▶ node ~/.codex-mcp/dist/index.js
                └─ @openai/codex-sdk ─▶ local Codex CLI runtime
```
![architecture](java-codex-architecture.drawio.png "Architecture of the Codex Java interoperability project")

The `java-client` module ships an executable JAR that can install a bundled copy of the MCP
server into `~/.codex-mcp/dist/index.js`.

## Quickstart

Prerequisites:

- Node.js 22+
- Java 17+
- Maven 3.9+
- A working Codex login (`codex login`) or an API key passed to the SDK

Build and test everything from the repository root:

```sh
npm --prefix mcp install
npm --prefix mcp run check
mvn -f java-client/pom.xml verify
```

Install the bundled server for Java clients:

```sh
mvn -f java-client/pom.xml package
java -jar java-client/target/codex-client-0.1.0-SNAPSHOT.jar install-codex-mcp
```

## MCP client configuration

When configuring a generic MCP client (for example, Claude Desktop), point it at the built server
entry point:

```json
{
  "mcpServers": {
    "codex-cli": {
      "command": "node",
      "args": ["/absolute/path/to/codex-java-client/mcp/dist/index.js"]
    }
  }
}
```

For a single-file distribution, use `mcp/dist-bundle/index.js` (see [mcp/README.md](mcp/README.md)).

## Tools

- `thread.start`: accepts optional `client` and `options`; returns `threadId`. Does not run a prompt.
- `thread.run`: requires `threadId` and nonempty `input`. Optional `stream` defaults to false.
  Optional `outputSchema` is a JSON Schema passed to Codex.
- `thread.resume`: requires a persisted Codex thread ID, accepts the same settings, and returns `threadId`.

Use the returned `threadId` for subsequent runs in this server process. The result includes the
(possibly updated) `threadId`, `finalResponse`, completed `items`, and `usage`. With `outputSchema`,
it also includes parsed JSON as `output`.

Persist `threadId` to resume after a server restart.

`thread.start` returns a server-local `threadId` until the first turn starts; once the persistent id
is known, the server migrates the live entry so the returned `threadId` becomes that persistent id.

One run at a time is permitted on each thread.

Start arguments:

```json
{
  "options": {
    "workingDirectory": "/absolute/path/to/project",
    "skipGitRepoCheck": true,
    "sandboxMode": "read-only",
    "approvalPolicy": "never",
    "additionalDirectories": ["/absolute/path/to/shared"]
  },
  "client": {
    "env": { "PATH": "/usr/local/bin:/usr/bin:/bin" },
    "config": { "show_raw_agent_reasoning": false }
  }
}
```

`options` also supports `model` and `networkAccessEnabled`. `client` supports `codexPathOverride`,
`baseUrl`, `apiKey`, and raw TOML `configOverrides`. Omit `env` to inherit the server's environment;
an explicit `env` replaces it, so include needed variables such as PATH, HOME, and authentication
settings. The SDK may inject required variables.

## Streaming and structured output

Send this MCP `tools/call` request after creating a thread:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "tools/call",
  "params": {
    "name": "thread.run",
    "arguments": {
      "threadId": "THREAD_ID_FROM_START",
      "input": "Summarize the project",
      "stream": true,
      "outputSchema": {
        "type": "object",
        "properties": { "summary": { "type": "string" } },
        "required": ["summary"],
        "additionalProperties": false
      }
    },
    "_meta": { "progressToken": "run-2" }
  }
}
```

Every SDK event becomes `notifications/progress` with the same token, an increasing event count in
`progress`, and the JSON event encoded in `message`. No total is claimed.

MCP cancellation is forwarded to the SDK's AbortSignal. CLI failures, failed turns, invalid
structured JSON, and unknown thread IDs return `isError: true`.

## Development

Within `mcp/`, `npm run build` compiles strict TypeScript. `npm test` uses in-memory MCP peers and a
fake SDK, without authentication, model spending, or filesystem changes by Codex.

From the repository root, `mvn -f java-client/pom.xml verify` builds the Java client and runs its
offline unit and stdio contract tests against the built server.

References: [Codex SDK](https://github.com/openai/codex/tree/main/sdk/typescript),
[MCP progress](https://modelcontextprotocol.io/specification/2025-06-18/basic/utilities/progress).

