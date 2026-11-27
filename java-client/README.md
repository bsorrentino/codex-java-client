# Codex CLI MCP Java client

Maven reference implementation using the [official MCP Java SDK](https://github.com/modelcontextprotocol/java-sdk),
pinned to **0.18.5**.

This module provides:

- `CodexClient`: a closeable, Reactor-based facade over `thread.start`, `thread.resume`, and `thread.run`.
- `CodexMcpInstaller`: an executable entry point that installs the bundled Node MCP server into
  `~/.codex-mcp/dist/index.js`.

Prerequisites:

- Java 17+
- Maven 3.9+
- Node.js 22+ (to run the MCP server)

The Codex SDK (inside the Node server) requires a working Codex login (`codex login`) or an API key.

## Getting started

Build the executable JAR:

```sh
mvn -f java-client/pom.xml package
```

During `generate-resources`, Maven runs `npm --prefix mcp install` and `npm --prefix mcp run bundle` to embed a
single-file Node server distribution in the JAR.

Install the bundled Node MCP server:

```sh
java -jar java-client/target/codex-client-0.1.0-SNAPSHOT.jar install-codex-mcp
```

That command installs a stable per-user layout:

```text
~/.codex-mcp/
└── dist/
    └── index.js
```

`CodexClient` always launches the server from that installed location.

### Minimal usage:

```java
try (var client = CodexClient.builder()
        .env(System.getenv())
        .timeout(Duration.ofMinutes(10))
        .build()) {
    client.initialize().block();
    client.listTools().block();
}
```

Force auto installation of the MCP server:

```java
try (var client = CodexClient.builder()
        .env(System.getenv())
        .timeout(Duration.ofMinutes(10))
        .installMcp(true)
        .build()) {
    client.initialize().block();
    client.listTools().block();
}
```

From the repository root, a quick “build everything” loop is:

```sh
npm --prefix mcp install
npm --prefix mcp run check
mvn -f java-client/pom.xml verify
```

The published artifact is `io.github.bsorrentino:codex-client:0.1.0-SNAPSHOT`.

## Runnable example

[CodexMcpExample.java](src/test/java/CodexMcpExample.java) is a [JBang](https://www.jbang.dev/) application that
executes one real streamed Codex turn. Unlike tests, it requires `codex login` or API credentials in the environment.

From the repository root:

```sh
mvn -f java-client/pom.xml install
java -jar java-client/target/codex-client-0.1.0-SNAPSHOT.jar install-codex-mcp
jbang java-client/src/test/java/CodexMcpExample.java
```

The example uses read-only sandboxing and `approvalPolicy=never`. It forwards the host environment to the server.
Progress is printed to stderr and completed agent message text is printed to stdout.

## API and lifecycle

`CodexClient` owns one Node subprocess (stdio transport) for the lifetime of the instance.

Lifecycle:

1. Construct: `CodexClient.builder()...build()`
2. Initialize once: `initialize()`
3. Start or resume a thread: `start(...)` / `resume(...)`
4. Run turns: `run(...)` (buffered) or `runStreamed(...)` (progress notifications)
5. Close when done

| Method | Result and behavior |
| --- | --- |
| `listTools()` | Server tool names, descriptions and input schemas |
| `start(clientSettings, options)` | JSON with a server-local `threadId` |
| `resume(threadId, clientSettings, options)` | JSON with `threadId` (re-attached to the live server) |
| `run(threadId, input, outputSchema)` | Buffered JSON result; null schema means plain text |
| `runStreamed(threadId, input, outputSchema)` | `Flux<ProgressNotification>` with correlated typed events |
| `callTool(name, arguments)` | Generic decoded tool call for additional server functionality |

Start and resume accept every server-supported `client` and `options` field; see
[mcp tool docs](../mcp/README.md#tools). The Java wrappers forward those maps as-is.

## Typed progress messages

[`CodexEvent`](src/main/java/io/github/bsorrentino/codex/CodexEvent.java) represents the Codex SDK’s thread, turn,
item and error events. These payloads are carried by MCP progress notifications.

For example, inside a subscriber:

```java
if (notification.message() instanceof CodexEvent.ItemCompleted completed
        && completed.item() instanceof CodexEvent.AgentMessage message) {
    System.out.println(message.text());
}
```

For serialization, use a Jackson 3 mapper’s `writerFor(CodexEvent.class)` (or `CodexEvent[].class` for arrays) to
preserve `type` discriminators.

## Test coverage

`mvn test` runs unit tests plus cross-language contract tests using the official Java SDK over actual stdio.
The fixture imports the production TypeScript server and replaces only its Codex factory. Tests use no credentials,
CLI execution, network services, or paid model calls.

Jackson model tests decode and round-trip every event in `.agent/specs/messages.json`, including nested polymorphism,
Unicode, null vs. zero exit codes, 64-bit and missing token counts, additive fields, and unsupported discriminators.

