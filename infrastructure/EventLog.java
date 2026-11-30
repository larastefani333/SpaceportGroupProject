package infrastructure;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import model.Event;
import model.RequestType;
import model.User;
import model.UserRole;

public class EventLog {

    // The server keeps its log with the other saved data, so it persists between runs and stays out of Git.
    public static final String DEFAULT_LOG_FILE = "data/saved/log.json";

    private final File logFile;

    /** The server's event log, kept in data/saved/log.json. */
    public EventLog() {
        this(new File(DEFAULT_LOG_FILE));
    }

    /** An event log kept in the given file. Tests use their own file so they never touch the real log. */
    public EventLog(File logFile) {
        this.logFile = logFile;
    }

    public synchronized void logEvent(Event event) {
        // record event
        String eventID = event.getEventID();
        RequestType eventType = event.getEventType();
        User user = event.getUser();
        String userName = user == null ? "system" : user.getUsername();
        String userId = user == null ? "" : user.getUserID();
        LocalDateTime timestamp = event.getTimestamp();
        String description = event.getDescription();
        Map<String, String> associatedIDs = event.getAssociatedIDs();

        String escapedEventType = escape(event.getEventType().getDisplayName());
        String escapedUser  = escape(userName);
        String escapedUserID = escape(userId);
        String escapedTimestamp = escape(event.getTimestamp().toString());
        String escapedDescription = escape(event.getDescription());

        File file = createFile();
        File folder = file.getAbsoluteFile().getParentFile();
        if (folder != null) {
            folder.mkdirs();
        }
        Path path = Path.of(file.getAbsolutePath());
        boolean isNewFile = !file.exists() || file.length() == 0;

        String existingContent = "";
        if (!isNewFile) {
            try {
                existingContent = Files.readString(path);
            } catch (IOException e) {
                throw new RuntimeException("Failed to read existing log file", e);
            }
        }

        try (FileWriter myWriter = new FileWriter(file.getPath()))
        {
            // NEED TO CHECK IF FILE IS EMPTY
            // ONLY IF IT IS, ADD OPENING BRACKET BELOW
            if (isNewFile) {
                myWriter.write("{\n");
                eventObjectAsJson(myWriter, eventID, escapedEventType, escapedUser, escapedUserID, escapedTimestamp, escapedDescription, associatedIDs);
            }
            else {
                // returns -1 if it does not exist
                int lastBracketIndex = existingContent.lastIndexOf('}');

                if (lastBracketIndex != -1)
                {
                    String currentJsons = existingContent.substring(0, lastBracketIndex).stripTrailing();
                    // need to append a comma to end of previous json object before adding new one
                    myWriter.write(currentJsons + ",\n");
                    eventObjectAsJson(myWriter, eventID, escapedEventType, escapedUser, escapedUserID, escapedTimestamp,escapedDescription, associatedIDs);
                }
            }

            myWriter.write("}");
        } catch (IOException e) {
            throw new RuntimeException("Unable to write to log file", e);
        }
    }

    public String escape(String text) {
        if (text == null)
        {
            return "";
        }
        return text.replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    public static void eventObjectAsJson(FileWriter myWriter, String eventID, String eventType, String user, String userId, String timestamp, String description, Map<String, String> associatedIDs) throws IOException {
        int entries = 0;

        myWriter.write("  \"" + eventID + "\": {\n");
        myWriter.write(String.format("\"Event Type\"" + ": " + "\"%s\",", eventType).indent(4));
        myWriter.write(String.format("\"User\"" + ": " + "\"%s\",", user).indent(4));
        myWriter.write(String.format("\"User ID\"" + ": " + "\"%s\",", userId).indent(4));
        myWriter.write(String.format("\"Timestamp\"" + ": " + "\"%s\",", timestamp).indent(4));
        myWriter.write(String.format("\"Description\"" + ": " + "\"%s\",", description).indent(4));
        myWriter.write("\"Associated IDs\": {".indent(4));
        for (Map.Entry<String, String> entry : associatedIDs.entrySet()) {
            String comma = entries < associatedIDs.size() - 1 ? "," : "";
            myWriter.write(String.format("\"%s\": \"%s\"%s", entry.getKey(), entry.getValue(), comma).indent(8));
            entries++;
        }
        myWriter.write("}".indent(4));
        myWriter.write("}\n".indent(2));
    }

    public File createFile()
    {
        return logFile;
    }

    public synchronized List<Event> getEventHistory(File logs) {
        // get event history
        List<Event> history = new ArrayList<>();
        File file = createFile();
        Path path = Path.of(file.getAbsolutePath());

        if (!file.exists() || file.length() == 0) {
            return history;
        }

        try {
            String content = Files.readString(path);

            // https://medium.com/@kaustubh.saha/regular-expressions-in-java-b806152aaa93
            Pattern pattern = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\\{(.*?)\\}", Pattern.DOTALL);
            Matcher matcher = pattern.matcher(content);

            while (matcher.find()) {
                String eventID = matcher.group(1);
                String blockBody = matcher.group(2);

                String rawType = getJsonValue(blockBody, "Event Type");
                String rawUser = getJsonValue(blockBody, "User");
                String rawUserId = getJsonValue(blockBody, "User ID");
                LocalDateTime timestamp = LocalDateTime.parse(getJsonValue(blockBody, "Timestamp"));

                // Parse associatedIDs using the helper method
                Map<String, String> associatedIDs = getJsonMap(blockBody, "Associated IDs");

                RequestType eventType = RequestType.fromDisplayName(rawType);
                User user = new User(rawUserId, rawUser)
                {
                    @Override
                    public UserRole getRole() {
                        return null;
                    }
                };

                // Pass associatedIDs into the Event constructor
                Event event = new Event(eventID, eventType, user, associatedIDs, timestamp);
                history.add(event);
            }

        } catch (IOException e) {
            throw new RuntimeException("Failed to read event log file", e);
        }
        return history;
    }

    // getting json value from string of file contents using the key E.g. value for user
    private String getJsonValue(String json, String key) {
        String searchPrefix = "\"" + key + "\": \"";
        int startIndex = json.indexOf(searchPrefix);
        int valueStart = startIndex + searchPrefix.length();
        int valueEnd = json.indexOf("\"", valueStart);

        return json.substring(valueStart, valueEnd);
    }

    private Map<String, String> getJsonMap(String json, String key) {
        Map<String, String> map = new HashMap<>();
        String searchPrefix = "\"" + key + "\": {";

        int startIndex = json.indexOf(searchPrefix);
        if (startIndex == -1) {
            return map; // Return empty map if key is not found
        }

        int blockStart = startIndex + searchPrefix.length();
        int blockEnd = json.indexOf("}", blockStart);
        if (blockEnd == -1) {
            blockEnd = json.length();
        }

        String mapContent = json.substring(blockStart, blockEnd);

        // Split line by line and extract "key": "value"
        for (String line : mapContent.split("\n")) {
            line = line.trim();
            if (line.endsWith(",")) {
                line = line.substring(0, line.length() - 1);
            }
            if (line.contains(":")) {
                String[] parts = line.split(":", 2);
                String mapKey = unescape(parts[0].trim().replace("\"", ""));
                String mapValue = unescape(parts[1].trim().replace("\"", ""));
                map.put(mapKey, mapValue);
            }
        }

        return map;
    }

    private String unescape(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        // Replace escaped control sequences back to their original literals
        return input.replace("\\\"", "\"")
                .replace("\\n", "\n")   // \n
                .replace("\\r", "\r")   // \r
                .replace("\\t", "\t")   // \t
                .replace("\\\\", "\\"); // \\
    }

    public List<Event> getEventsByType(RequestType eventType) {
        List<Event> events = getEventHistory(new File(createFile().getAbsolutePath()));
        List<Event> eventsOfType = new ArrayList<>();
        for (Event event : events) {
            if (event.getEventType() == eventType) {
                eventsOfType.add(event);
            }
        }
        return eventsOfType;
    }

}