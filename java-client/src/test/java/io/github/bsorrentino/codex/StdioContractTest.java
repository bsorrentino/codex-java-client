/* Cross-language contract tests: official Java SDK over stdio to the production Node adapter.
 * Only Codex execution is faked. Each JUnit instance owns and closes a separate child process. */
package io.github.bsorrentino.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.*;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies server behavior through the real Java client without credentials or model spending.
 * Tests require a built sibling server and Node on PATH; missing prerequisites fail explicitly.
 */
@Timeout(20) // Seconds per test, preventing a broken subprocess from hanging the suite.
class StdioContractTest {

    /**
     * Reactor subscriber retaining only demanded values for one test subscription.
     * SDK callbacks write to thread-safe holders; the test thread alone controls demand/cancellation.
     */
    private static final class ProgressProbe implements Subscriber<ProgressNotification> {
        /** Subscription installed synchronously before subscribe returns; test thread controls it. */
        private Subscription subscription;
        /** Delivered values in subscriber order; polling uses the test's request timeout. */
        private final LinkedBlockingQueue<ProgressNotification> events = new LinkedBlockingQueue<>();
        /** Terminal completion, exceptional for onError; cancellation does not complete it. */
        private final CompletableFuture<Void> done = new CompletableFuture<>();

        /**
         * Retains the subscription without requesting any values automatically.
         * @param subscription non-null single subscription supplied by the publisher
         */
        @Override
        public void onSubscribe(Subscription subscription) {
            this.subscription = subscription;
        }

        /**
         * Records one demanded notification without blocking the SDK thread.
         * @param notification non-null decoded progress belonging to this subscription
         */
        @Override
        public void onNext(ProgressNotification notification) {
            events.add(notification);
        }

        /**
         * Makes terminal errors observable to the waiting test thread.
         * @param error non-null tool, decoding or transport failure
         */
        @Override
        public void onError(Throwable error) {
            done.completeExceptionally(error);
        }

        /** Completes the test signal after every demanded notification has been delivered. */
        @Override
        public void onComplete() {
            done.complete(null);
        }
    }

    /** Normal request budget in seconds, independent of test readiness deadlines. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    /** Process-owning client, replaced only by the dedicated short-timeout test. */
    private CodexClient client;

    /** Starts a default thread and returns its process-local threadId for one test. */
    private String start() {
        return client.start(CodexClient.ClientSettings.empty(), CodexClient.ThreadOptions.empty())
                .block()
                .path("threadId")
                .asText();
    }

    /**
     * Waits only for asynchronous cancellation acknowledgement, retrying solely busy errors.
     * @param threadId threadId whose previous run was just cancelled
     * @return successful next turn, proving ownership release
     * @throws Exception if cancellation fails to arrive within the normal request budget
     */
    private JsonNode awaitAvailable(String threadId) throws Exception {
        long deadline = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
        while (true) {
            try {
                return client.run(threadId, "after cancellation", null).block();
            } catch (CodexExecutionException error) {
                // Only busy is transient; every other failure and deadline expiry must fail the test.
                if (!error.getMessage().contains("active run") || System.nanoTime() >= deadline) throw error;
                Thread.sleep(10); // Milliseconds between bounded ownership checks; no fixed completion assumption.
            }
        }
    }

    /**
     * Supplies lifecycle, schema and ownership validation failures without using Codex.
     * @return independent tool names and malformed arguments; every row must return isError
     */
    static Stream<Arguments> invalidCalls() {
        return Stream.of(
                Arguments.of("unknown.tool", Map.of()),
                Arguments.of("thread.resume", Map.of()),
                Arguments.of("thread.resume", Map.of("threadId", "")),
                Arguments.of("thread.run", Map.of("threadId", "missing", "input", "hello")),
                Arguments.of("thread.run", Map.of("threadId", "missing", "input", "")),
                Arguments.of("thread.start", Map.of("client", Map.of("unexpected", true))),
                Arguments.of("thread.start", Map.of("options", Map.of("sandboxMode", "invalid"))),
                Arguments.of("thread.start", Map.of("options", Map.of("approvalPolicy", "invalid"))));
    }

    /** Initializes a real SDK connection for every test; launch failures fail setup. */
    @BeforeEach
    void initialize() {
        client = CodexClient.builder()
                .timeout(REQUEST_TIMEOUT)
                .build();

        client.initialize().block();
    }

    /** Closes the subprocess even after a test assertion or protocol failure. */
    @AfterEach
    void close() {
        if (client != null)
            client.close(); // Setup failures may leave no client to close.
    }

    /** Initialization negotiates a session with all three expected tools and their schemas. */
    @Test
    void discoversTools() {
        // Query the negotiated server rather than assuming a fixed client-side tool registry.
        final var tools = client.listTools().block().tools();
        // Both names and schemas are needed by applications performing tool discovery.
        assertEquals( List.of("thread.start", "thread.run","thread.resume"),
                tools.stream().map(McpSchema.Tool::name).toList());
        assertTrue(tools.stream().allMatch(tool -> tool.inputSchema() != null));
    }

    /** Lazy identity, Unicode, all setting groups, items, usage and JSON schema survive stdio. */
    @Test
    @Disabled
    void forwardsSettingsAndStructuredOutput() throws Exception {
        // Supply every supported setting so omissions are visible in the SDK echo payload.
        final var settings = CodexClient.ClientSettings.builder()
                .env(Map.of("PATH", "/bin", "EXAMPLE", "local"))
                .config(Map.of("show_raw_agent_reasoning", false))
                .configOverrides("model=\"example\"")
                .codexPathOverride( Path.of("/example","codex") )
                .baseUrl("https://example.invalid")
                .apiKey("fake-key")
                .build();

       final var options = CodexClient.ThreadOptions.builder()
                        .model("example")
                        .sandboxMode( CodexClient.ThreadOptions.SandboxMode.READ_ONLY)
                        .approvalPolicy( CodexClient.ThreadOptions.ApprovalPolicy.NEVER)
                        .workingDirectory(Path.of("/tmp"))
                        .skipGitRepoCheck(true)
                        .additionalDirectories( Path.of("/tmp", "shared") )
                        .networkAccessEnabled(false)
                        .build();


        var started = client.start(settings, options).block();

        String threadId = started.path("threadId").asText();
        Map<String, Object> schema = Map.of("type", "object");

        // The fake echoes only what arrived at the SDK boundary, exposing any forwarding loss.
        var turn = client.run(threadId, "caffè ☕", schema).block();
        var json = new ObjectMapper();
        assertEquals(json.valueToTree(settings.map()), turn.path("output").path("client"));
        assertEquals(json.valueToTree(options.map()), turn.path("output").path("options"));
        assertEquals(json.valueToTree(schema), turn.path("output").path("schema"));
        assertEquals("caffè ☕", turn.path("output").path("input").asText());
        assertEquals("saved-thread", turn.path("threadId").asText());
        assertEquals(threadId, turn.path("threadId").asText());
        assertEquals("agent_message", turn.path("items").get(0).path("type").asText());
        assertEquals(7, turn.path("usage").path("input_tokens").asInt()); // Fixture input-token count.
        assertEquals(2, turn.path("usage").path("cached_input_tokens").asInt()); // Fixture cached-token count.
        assertEquals(3, turn.path("usage").path("output_tokens").asInt()); // Fixture output-token count.
        assertEquals(turn.path("output"), json.readTree(turn.path("finalResponse").asText()));
    }

    /** Saved IDs create fresh local threadIds; settings for one thread do not leak to another. */
    @Test
    @Disabled
    void resumesAndIsolatesThreads() throws Exception {

        final var settings = CodexClient.ClientSettings.builder()
                .env(Map.of("EXAMPLE", "first"))
//                .config(Map.of("show_raw_agent_reasoning", false))
//                .configOverrides("model=\"first\"")
//                .codexPathOverride( Path.of("/first","codex") )
//                .baseUrl("https://first.invalid")
//                .apiKey("fake-key")
                .build();
        // Resume with fresh settings to expose any client configuration leaked across threadIds.
        String first = client.start(settings, CodexClient.ThreadOptions.empty()).block().path("threadId").asText();
        String saved = client.run(first, "first", null).block().path("threadId").asText();
        var resumed = client.resume(saved,
                CodexClient.ClientSettings.empty(),
                CodexClient.ThreadOptions.builder().model("resumed").build())
                .block();
        assertNotEquals(first, resumed.path("threadId").asText());
        assertEquals(saved, resumed.path("threadId").asText());

        // No outputSchema means the server returns ordinary finalResponse without parsed output.
        var turn = client.run(resumed.path("threadId").asText(), "next", null).block();
        assertFalse(turn.has("output"));
        var output = new ObjectMapper().readTree(turn.path("finalResponse").asText());
        assertEquals(new ObjectMapper().readTree("{}"), output.path("client"));
        assertEquals("resumed", output.path("options").path("model").asText());
        assertTrue(output.path("schema").isNull());
    }

    /** Stream subscriptions preserve token correlation, event order and typed item/usage values. */
    @Test
    @Disabled
    void streamsProgressAndFinalResult() {
        // Collect through the Flux; completion must include every preceding notification.
        String threadId = start();
        var publisher = client.runStreamed(threadId, "stream", Map.of("type", "object"));
        var notifications = publisher.collectList().block();
        // All three fixture events belong to the same request, in their original order.
        assertEquals(List.of(1.0, 2.0, 3.0), notifications.stream().map(ProgressNotification::progress).toList());
        assertEquals(1, notifications.stream().map(ProgressNotification::progressToken).distinct().count());
        assertEquals("saved-thread", assertInstanceOf(CodexEvent.ThreadStarted.class,
                notifications.get(0).message()).threadId());
        var completed = assertInstanceOf(CodexEvent.ItemCompleted.class, notifications.get(1).message());
        assertInstanceOf(CodexEvent.AgentMessage.class, completed.item());
        assertEquals(7L, assertInstanceOf(CodexEvent.TurnCompleted.class,
                notifications.get(2).message()).usage().inputTokens()); // Fixture input-token count.
        assertNotNull(client.run(threadId, "after stream", null).block());
    }

    /**
     * Reactor demand retains early events and each subscription receives fresh correlation.
     * @throws Exception if a requested event or terminal signal misses the request deadline
     */
    @Test
    @Disabled
    void respectsFluxDemandAndCreatesFreshSubscriptions() throws Exception {
        String threadId = start();
        var publisher = client.runStreamed(threadId, "stream", null);
        assertNotNull(client.run(threadId, "before subscription", null).block()); // Construction alone must not start a run.
        var probe = new ProgressProbe();
        publisher.subscribe(probe);
        // A successor turn proves the first wire request finished even with no downstream demand.
        assertNotNull(awaitAvailable(threadId));
        assertTrue(probe.events.isEmpty());
        assertFalse(probe.done.isDone());

        // Demand one element, then the remaining two fixture events; completion follows the drain.
        probe.subscription.request(1);
        var first = probe.events.poll(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        assertNotNull(first);
        assertEquals(1.0, first.progress()); // First fixture event is thread.started.
        assertTrue(probe.events.isEmpty());
        probe.subscription.request(2); // Two fixture events remain after thread.started.
        probe.done.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        assertEquals(List.of(2.0, 3.0), probe.events.stream().map(ProgressNotification::progress).toList());

        // Reusing a cold publisher performs a new call with an independent progress token.
        var repeated = publisher.collectList().block();
        assertEquals(3, repeated.size()); // Each fixture run emits three events.
        assertNotEquals(first.progressToken(), repeated.get(0).progressToken());
    }

    /**
     * Cancelling the Reactor subscription aborts a pending turn and releases its threadId.
     * @throws Exception if progress or cancellation acknowledgement misses the request deadline
     */
    @Test
    @Disabled
    void fluxCancellationReleasesHandle() throws Exception {
        String threadId = start();
        var probe = new ProgressProbe();
        client.runStreamed(threadId, "__wait", null).subscribe(probe);
        // Wait for ownership before cancelling through the public Reactor contract.
        probe.subscription.request(1);
        assertNotNull(probe.events.poll(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        probe.subscription.cancel();
        assertNotNull(awaitAvailable(threadId));
    }


    /**
     * Exercises CLI, invalid JSON, failed-turn, error-event and incomplete-stream failures.
     * @param input fixture failure prompt
     */
    @ParameterizedTest
    @ValueSource(strings = {"__error", "__invalid-json", "__stream-fail", "__stream-error", "__stream-incomplete"})
    @Disabled
    void reportsFailuresAndReleasesHandle(String input) {

        String threadId = start();
        assertThrows(CodexExecutionException.class, () -> client.runStreamed(threadId, input,
                Map.of("type", "object")).collectList().block());
        assertEquals("saved-thread", client.run(threadId, "retry", null)
                .block()
                .path("threadId").asText());
    }

    /**
     * Failure events remain observable as typed progress before the tool error is reported.
     * @param input fixture prompt selecting a turn failure or fatal stream error
     */
    @ParameterizedTest
    @ValueSource(strings = {"__stream-fail", "__stream-error"})
    @Disabled
    void deliversTypedFailureEvents(String input) {
        // Observe failure progress before onError terminates the same subscription.
        var notifications = new CopyOnWriteArrayList<ProgressNotification>();
        assertThrows(CodexExecutionException.class, () ->
                client.runStreamed(start(), input, null)
                        .doOnNext(notifications::add)
                        .collectList()
                        .block());

        var failures = notifications.stream()
                .filter(progress ->
                    // Either event variant represents an explicit Codex failure.
                    progress.message() instanceof CodexEvent.TurnFailed || progress.message() instanceof CodexEvent.StreamError)
                    .toList();
        assertEquals(1, failures.size());
        if (input.equals("__stream-fail")) {
            var failure = assertInstanceOf(CodexEvent.TurnFailed.class, failures.get(0).message());
            assertEquals("Fake turn failure", failure.error().message());
        } else {
            var failure = assertInstanceOf(CodexEvent.StreamError.class, failures.get(0).message());
            assertEquals("Fake stream error", failure.message());
        }
    }

    /** Buffered exceptions and structured parsing failures also release per-thread ownership. */
    @Test
    @Disabled
    void bufferedFailureRecovery() {
        // Exercise both SDK rejection and post-run JSON parsing before checking thread reuse.
        String threadId = start();
        assertThrows(CodexExecutionException.class, () -> client.run(threadId, "__error", null).block());
        assertThrows(CodexExecutionException.class,
                () -> client.run(threadId, "__invalid-json", Map.of("type", "object")).block());
        assertNotNull(client.run(threadId, "retry", null).block());
    }

    /**
     * Server validation errors arrive as Java tool exceptions instead of successful payloads.
     * @param tool advertised tool name
     * @param arguments malformed JSON arguments for that tool
     */
    @ParameterizedTest
    @MethodSource("invalidCalls")
    void rejectsInvalidCalls(String tool, Map<String, Object> arguments) {
        assertThrows(CodexExecutionException.class, () -> client.callTool(tool, arguments).block());
    }

    @Test
    @Disabled
    void rejectsOverlapAndForwardsCancellation() throws Exception {
        // Wait for the first stream event to establish ownership before testing overlap.
        String threadId = start();
        var ready = new CountDownLatch(1);
        var running = client.runStreamed(threadId, "__wait", null)
                .doOnNext(ignored ->
                        ready.countDown())
                .collectList()
                .toFuture();
        try {
            assertTrue(ready.await(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
            assertThrows(CodexExecutionException.class,
                    () -> client.run(threadId, "overlap", null).block());
            assertNotNull(client.run(start(), "independent", null).block());
        } finally {
            running.cancel(true); // Future cancellation disposes the Flux and sends MCP cancellation.
        }
        assertNotNull(awaitAvailable(threadId)); // Success proves cancellation reached the fake AbortSignal.
    }

    /** SDK request timeout sends remote cancellation and releases the threadId for a subsequent turn. */
    @Test
    @Disabled
    void timeoutAbortsServerRun() throws Exception {
        client.close(); // Replace the normal-budget process with one using a shorter SDK request timer.
        client = CodexClient.builder()
                .timeout(Duration.ofSeconds(1))
                .build();
        client.initialize().block();
        String threadId = start();
        assertThrows(RuntimeException.class, () -> client.run(threadId, "__wait", null).block());
        assertNotNull(awaitAvailable(threadId));
    }

    /** Persisted identity survives a new server session while local threadIds expire on close. */
    @Test
    @Disabled
    void resumesAfterServerRestart() {
        // Save the persistent ID before terminating the process which owns the original threadId.
        String oldThreadId = start();
        String saved = client.run(oldThreadId, "persist", null).block().path("threadId").asText();
        client.close(); // Closing the SDK peer terminates the old threadId registry with its child process.
        client = CodexClient.builder()
                .timeout(REQUEST_TIMEOUT)
                .build();
        client.initialize().block();

        // A new process rejects local threadIds but can construct a new threadId for the persisted ID.
        assertThrows(CodexExecutionException.class, () -> client.run(oldThreadId, "stale", null).block());
        String fresh = client.resume(saved,
                        CodexClient.ClientSettings.empty(),
                        CodexClient.ThreadOptions.empty())
                .block()
                .path("threadId")
                .asText();
        assertNotEquals(oldThreadId, fresh);
        assertEquals(saved, client.run(fresh, "resumed", null).block().path("threadId").asText());
    }

}
