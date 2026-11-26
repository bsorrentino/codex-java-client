# Codex CLI MCP

TypeScript stdio MCP server backed by the official `@openai/codex-sdk`.
Requires Node.js 22+ and a working Codex login (`codex login`) or an API key
provided to the SDK. The SDK launches Codex locally with the permissions of
its host. Connect this server only to trusted local clients.

Run the commands below from `server/`. For the Java reference client and the
overall layout, see the [repository guide](../README.md).

## Install and run

```sh
npm install
npm run check
npm start
```

MCP client configuration (replace the absolute path):

```json
{
  "mcpServers": {
    "codex-cli": {
      "command": "node",
      "args": ["/absolute/path/to/codex-cli-mcp/server/dist/index.js"]
    }
  }
}
```

## Tools

- `thread.start`: accepts optional `client` and `options`; returns a `thread`
  reference (`key` + nullable `id`). Does not run a prompt.
- `thread.run`: requires `thread` and nonempty `input`. Optional `stream`
  defaults to false. Optional `outputSchema` is a JSON Schema passed to Codex.
- `thread.resume`: requires a previous `thread` whose `id` is set, accepts the
  same settings, and returns a new `thread` reference.

Use the returned `thread` for subsequent runs in this server process. The
result includes the (possibly updated) `thread`, `finalResponse`, completed
`items`, and `usage`. With `outputSchema`, it also includes parsed JSON as
`output`.

Persist `thread.id` to resume after a server restart. The `thread.key` is
server-local until the first turn starts; once the persistent id is known, the
server migrates the live entry so `thread.key` becomes that persistent id.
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

`options` also supports `model` and `networkAccessEnabled`. `client` supports
`codexPathOverride`, `baseUrl`, `apiKey`, and raw TOML `configOverrides`. Omit `env` to inherit the server's
environment; an explicit `env` replaces it, so include needed variables such as
PATH, HOME, and authentication settings. The SDK may inject required variables.
Settings apply to that thread's SDK client and never change the server environment.
Secrets should normally be supplied through the server's launch environment.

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
      "thread": { "key": "THREAD_KEY_FROM_START", "id": null },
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

Every SDK event becomes `notifications/progress` with the same token, an
increasing event count in `progress`, and the JSON event encoded in `message`.
No total is claimed. The request stays open until the final result is available;
streaming is asynchronous event delivery, not a detached background job.
Clients must listen for progress, parse `message`, and allow a suitable timeout
for long Codex turns. Omitting the token in streaming mode returns a tool error.
Set `stream: false` for a buffered result with the same output shape.

MCP cancellation is forwarded to the SDK's AbortSignal. CLI failures, failed
turns, invalid structured JSON, and unknown threads return `isError: true`.
A failed run releases its thread for another attempt. Progress ends with the
request. Errors may contain CLI diagnostics; treat the MCP channel as private.

## Development

`npm run build` compiles strict TypeScript. `npm test` uses in-memory MCP peers
and a fake SDK, without authentication, model spending, or filesystem changes
by Codex. `npm run dev` runs the source through tsx.

## Single-file distribution

Run `npm run bundle` to type-check and produce `dist-bundle/index.js`. This
ES module includes the server and its JavaScript dependencies; deploy that file
without `node_modules`. The Java client packages it at `codex-mcp/dist/index.js`.

Run it with Node.js 22+: `node /absolute/path/to/dist-bundle/index.js`.
The native Codex CLI is installed separately. When starting or resuming a thread
from the standalone bundle, set `client.codexPathOverride` to the installed Codex
executable, for example `"/usr/local/bin/codex"`. The SDK's default binary
discovery relies on npm packages that are absent from the single-file deployment.

References: [Codex SDK](https://github.com/openai/codex/tree/main/sdk/typescript),
[MCP progress](https://modelcontextprotocol.io/specification/2025-06-18/basic/utilities/progress).
