package infrastructure;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import model.Event;
import model.RequestType;
import model.User;
import model.UserRole;

import static model.RequestType.CARGO_LOADED;

public class EventLog {

    private List<Event> event;

    public void logEvent(Event event) {
        // record event
        String eventID = event.getEventID();
        RequestType eventType = event.getEventType();
        User user = event.getUser();
        String userId = user.getUserID();
        LocalDateTime timestamp = event.getTimestamp();
        String description = event.getDescription();

        String escapedEventType = escape(event.getEventType().getDisplayName());
        String escapedUser  = escape(event.getUser().getUsername());
        String escapedUserID = escape(userId);
        String escapedTimestamp = escape(event.getTimestamp().toString());
        String escapedDescription = escape(event.getDescription());

        File file = createFile();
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
                eventObjectAsJson(myWriter, eventID, escapedEventType, escapedUser, escapedUserID, escapedTimestamp, escapedDescription);
            }
            else {
                // returns -1 if it does not exist
                int lastBracketIndex = existingContent.lastIndexOf('}');

                if (lastBracketIndex != -1)
                {
                    String currentJsons = existingContent.substring(0, lastBracketIndex).stripTrailing();
                    // need to append a comma to end of previous json object before adding new one
                    myWriter.write(currentJsons + ",\n");
                    eventObjectAsJson(myWriter, eventID, escapedEventType, escapedUser, escapedUserID, escapedTimestamp,escapedDescription);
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

    public static void eventObjectAsJson(FileWriter myWriter, String eventID, String eventType, String user, String userId, String timestamp, String description) throws IOException {

        myWriter.write("  \"" + eventID + "\": {\n");
        myWriter.write(String.format("\"Event Type\"" + ": " + "\"%s\",", eventType).indent(4));
        myWriter.write(String.format("\"User\"" + ": " + "\"%s\",", user).indent(4));
        myWriter.write(String.format("\"User ID\"" + ": " + "\"%s\",", timestamp).indent(4));
        myWriter.write(String.format("\"Timestamp\"" + ": " + "\"%s\",", timestamp).indent(4));
        myWriter.write(String.format("\"Description\"" + ": " + "\"%s\"", description).indent(4));
        myWriter.write("}\n".indent(2));
    }

    public File createFile()
    {
        try {
            File myObj = new File("log.json");
            return myObj;
        } catch (Exception e) {
            System.out.println(e.getMessage());
        }
        return null;
    }

    public List<Event> getEventHistory(File logs) {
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
                // stores eventId (match of regex)
                String eventID = matcher.group(1);
                // stores event details
                String blockBody = matcher.group(2);

                String rawType = getJsonValue(blockBody, "Event Type");
                String rawUser = getJsonValue(blockBody, "User");
                String rawUserId = getJsonValue(blockBody, "User ID");

                // get eventType
                RequestType eventType = RequestType.fromDisplayName(rawType);

                // create user for class
                User user = new User(rawUserId, rawUser)
                {
                    @Override
                    public UserRole getRole() {
                        return null;
                    }
                };

                // make event
                Event event = new Event(eventID, eventType, user, Map.of());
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
