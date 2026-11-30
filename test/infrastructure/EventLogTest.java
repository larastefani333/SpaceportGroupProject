package test.infrastructure;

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

import static org.junit.jupiter.api.Assertions.*;

class EventLogTest {

    private EventLog eventLog;
    private static final String LOG_FILE_PATH = "log.json";

    @BeforeEach
    void setUp() {
        eventLog = new EventLog();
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
}