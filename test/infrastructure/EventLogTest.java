package infrastructure;

import infrastructure.EventLog;
import model.Event;
import model.RequestType;
import model.User;
import model.UserRole;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class EventLogTest {

    private EventLog eventLog;
    private static final String LOG_FILE_PATH = "test-log.json";   // never the real log

    @BeforeEach
    void setUp() {
        eventLog = new EventLog(new File(LOG_FILE_PATH));
        deleteLogFile();
    }

    @AfterEach
    void tearDown() {
        deleteLogFile();
    }

    private void deleteLogFile() {
        File file = new File(LOG_FILE_PATH);
        if (file.exists()) {
            file.delete();
        }
    }

    private User createTestUser(String id, String username) {
        return new User(id, username) {
            @Override
            public UserRole getRole() {
                return null;
            }
        };
    }

    @Test
    @DisplayName("Should create log file and write single event with Associated IDs")
    void testLogSingleEvent() throws IOException {
        User user = createTestUser("U-100", "alice");
        Map<String, String> associatedIDs = Map.of("cargoID", "C-01", "bayID", "B-02");
        Event event = new Event("EVT-001", RequestType.CARGO_LOADED, user, associatedIDs);

        eventLog.logEvent(event);

        File logFile = new File(LOG_FILE_PATH);
        assertTrue(logFile.exists(), "log.json file should be created");

        String content = Files.readString(Path.of(LOG_FILE_PATH));
        assertTrue(content.contains("\"EVT-001\""), "JSON should contain event ID");
        assertTrue(content.contains("\"Event Type\": \"Load Cargo\""), "JSON should contain event type display name");
        assertTrue(content.contains("\"User\": \"alice\""), "JSON should contain username");
        assertTrue(content.contains("\"cargoID\": \"C-01\""), "JSON should contain associated cargo ID");
        assertTrue(content.contains("\"bayID\": \"B-02\""), "JSON should contain associated bay ID");
    }

    @Test
    @DisplayName("Should append multiple events to log.json maintaining valid JSON format")
    void testLogMultipleEventsAppend() {
        User user1 = createTestUser("U-01", "alice");
        User user2 = createTestUser("U-02", "bob");

        Event event1 = new Event("EVT-001", RequestType.CARGO_LOADED, user1, Map.of("cargoID", "C-01"));
        Event event2 = new Event("EVT-002", RequestType.CARGO_UNLOADED, user2, Map.of("cargoID", "C-02"));

        eventLog.logEvent(event1);
        eventLog.logEvent(event2);

        List<Event> history = eventLog.getEventHistory(new File(LOG_FILE_PATH));
        assertEquals(2, history.size(), "Should parse exactly 2 events from the log history");
        assertEquals("EVT-001", history.get(0).getEventID());
        assertEquals("EVT-002", history.get(1).getEventID());
    }

    @Test
    @DisplayName("Should correctly reconstruct Event objects and Associated IDs in getEventHistory()")
    void testGetEventHistory() {
        User user = createTestUser("U-03", "charlie");
        Map<String, String> associatedIDs = Map.of("transportID", "T-99");
        Event event = new Event("EVT-100", RequestType.BAY_ALLOCATED, user, associatedIDs);

        eventLog.logEvent(event);

        List<Event> history = eventLog.getEventHistory(new File(LOG_FILE_PATH));
        assertEquals(1, history.size());

        Event retrieved = history.get(0);
        assertEquals("EVT-100", retrieved.getEventID());
        assertEquals(RequestType.BAY_ALLOCATED, retrieved.getEventType());
        assertEquals("charlie", retrieved.getUser().getUsername());
        assertEquals("U-03", retrieved.getUser().getUserID());
        assertEquals("T-99", retrieved.getAssociatedIDs().get("transportID"));
    }

    @Test
    @DisplayName("Should filter events correctly by RequestType using getEventsByType()")
    void testGetEventsByType() {
        User user = createTestUser("UJ-04", "dave");
        Event e1 = new Event("EVT-01", RequestType.CARGO_LOADED, user, Map.of());
        Event e2 = new Event("EVT-02", RequestType.BAY_ALLOCATED, user, Map.of());
        Event e3 = new Event("EVT-03", RequestType.CARGO_LOADED, user, Map.of());

        eventLog.logEvent(e1);
        eventLog.logEvent(e2);
        eventLog.logEvent(e3);

        List<Event> cargoEvents = eventLog.getEventsByType(RequestType.CARGO_LOADED);
        assertEquals(2, cargoEvents.size(), "Should retrieve 2 CARGO_LOADED events");

        List<Event> bayEvents = eventLog.getEventsByType(RequestType.BAY_ALLOCATED);
        assertEquals(1, bayEvents.size(), "Should retrieve 1 BAY_ALLOCATED event");
    }

    @Test
    @DisplayName("Should return an empty list when log file does not exist")
    void testGetEventHistoryWhenFileMissing() {
        List<Event> history = eventLog.getEventHistory(new File("non_existent.json"));
        assertNotNull(history);
        assertTrue(history.isEmpty());
    }

    @Test
    @DisplayName("Should properly escape and unescape control characters and double quotes")
    void testEscapingHelperMethods() {
        String inputWithQuotesAndNewlines = "Description with \"quotes\" and \n newline";

        String escaped = eventLog.escape(inputWithQuotesAndNewlines);
        assertTrue(escaped.contains("\\\""), "Escaped string should contain escaped quotes");
        assertTrue(escaped.contains("\\n"), "Escaped string should contain literal \\n");

        assertEquals("", eventLog.escape(null), "Null input to escape should return empty string");
    }

    @Test
    @DisplayName("Concurrent writes from many terminals are all recorded exactly once")
    void concurrentLogsAreAllRecorded() throws InterruptedException {
        int threadCount = 50;
        User user = createTestUser("U-01", "alice");

        runConcurrently(threadCount, i -> {
            eventLog.logEvent(new Event("EVT-" + i, RequestType.CARGO_LOADED, user, Map.of("transportID", "T" + i)));
            return true;
        });

        List<Event> history = eventLog.getEventHistory(null);
        assertEquals(threadCount, history.size(), "Every event should be in the log exactly once");
        for (int i = 0; i < threadCount; i++) {
            String id = "EVT-" + i;
            assertTrue(history.stream().anyMatch(e -> e.getEventID().equals(id)), id + " is missing from the log");
        }
    }

    @Test
    @DisplayName("Terminals viewing the log while others write to it always read a complete log")
    void readingWhileWritingAlwaysSeesACompleteLog() throws InterruptedException {
        int writers = 20;
        User user = createTestUser("U-01", "alice");

        // Even-numbered threads write an event; odd-numbered threads read the whole log at the same time.
        boolean[] results = runConcurrently(writers * 2, i -> {
            if (i % 2 == 0) {
                eventLog.logEvent(new Event("EVT-" + i, RequestType.CARGO_LOADED, user, Map.of("transportID", "T" + i)));
                return true;
            }
            List<Event> seen = eventLog.getEventHistory(null);
            return seen.size() <= writers;   // a reader must never see a half-written or corrupted log
        });

        for (boolean result : results) {
            assertTrue(result);
        }
        assertEquals(writers, eventLog.getEventHistory(null).size(), "Every write should be in the log exactly once");
    }

    /**
     * Helper methods for the concurrency tests (same approach as the service tests).
     */
    private interface Task {
        boolean run(int threadNumber);
    }

    private boolean[] runConcurrently(int threadCount, Task task) throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        StartGate gate = new StartGate();
        boolean[] results = new boolean[threadCount];
        Throwable[] errors = new Throwable[threadCount];

        for (int i = 0; i < threadCount; i++) {
            int threadNumber = i;
            executor.execute(() -> {
                try {
                    gate.waitUntilOpen();
                    results[threadNumber] = task.run(threadNumber);
                } catch (Throwable t) {
                    errors[threadNumber] = t;
                }
            });
        }

        gate.open();
        executor.shutdown();

        long deadline = System.currentTimeMillis() + 10_000;
        while (!executor.isTerminated()) {
            if (System.currentTimeMillis() > deadline) {
                fail("Threads did not finish within 10 seconds (possible deadlock).");
            }
            Thread.sleep(1);
        }
        for (Throwable error : errors) {
            if (error != null) {
                fail("A thread threw an exception: " + error);
            }
        }
        return results;
    }

    private static class StartGate {
        private boolean open = false;

        synchronized void waitUntilOpen() throws InterruptedException {
            while (!open) {
                wait();
            }
        }

        synchronized void open() {
            open = true;
            notifyAll();
        }
    }
}