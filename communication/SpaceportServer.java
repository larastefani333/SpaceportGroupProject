package communication;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import infrastructure.DataManager;
import infrastructure.DepartureScheduler;
import infrastructure.EventLog;
import model.*;
import service.CargoService;
import service.DockingService;
import service.EventManager;
import service.MaintenanceService;
import service.NotificationService;
import service.TransportService;

public class SpaceportServer {

    // Relative to the working directory, which is the project folder when run from IntelliJ.
    private static final Path SAMPLE_DATA_FOLDER = Path.of("data", "sample");
    private static final Path SAVED_DATA_FOLDER = Path.of("data", "saved");

    private final int port;
    private ServerSocket serverSocket;
    private ExecutorService threadPool;
    // volatile: stop() runs on the console thread and the accept loop must see the change straight away.
    private volatile boolean running;
    // Where stop() saves the data, or null to not save (e.g. in tests).
    private final Path saveFolder;
    // Guards starting and stopping, so they can't overlap; stopped means stop() has been called.
    private final Object lifecycleLock = new Object();
    private boolean stopped = false;

    private final CargoService cargoService;
    private final DockingService dockingService;
    private final MaintenanceService maintenanceService;
    private final TransportService transportService;
    private final NotificationService notificationService;
    private final EventManager eventManager;
    private final EventLog eventLog;
    private final DepartureScheduler departureScheduler;
    private final DataManager dataManager;

    private final List<ConnectionHandler> connections;

    public SpaceportServer(int port) throws IOException {
        this(port, chooseDataFolder(), SAVED_DATA_FOLDER);
    }

    public SpaceportServer(int port, Path dataFolder) throws IOException {
        this(port, dataFolder, null);
    }

    public SpaceportServer(int port, Path dataFolder, Path saveFolder) throws IOException {
        this.port = port;
        this.saveFolder = saveFolder;
        this.connections = new ArrayList<>();
        this.transportService = new TransportService();
        this.cargoService = new CargoService(transportService);
        this.dockingService = new DockingService(transportService);
        this.maintenanceService = new MaintenanceService(transportService);

        this.notificationService = new NotificationService(this);
        this.eventLog = new EventLog();
        this.eventManager = new EventManager(eventLog, notificationService);

        this.departureScheduler = new DepartureScheduler(transportService, dockingService, eventManager, 1000);

        this.dataManager = new DataManager();
        dataManager.loadSystemData(dataFolder, transportService, dockingService, maintenanceService);
        System.out.println("Loaded " + transportService.getTransports().size() + " transports, "
                + dockingService.getBays().size() + " docking bays and "
                + maintenanceService.getTeams().size() + " maintenance teams from " + dataFolder.toAbsolutePath());

        this.running = false;
    }

    public static void main(String[] args) {
        try {
            SpaceportServer server = new SpaceportServer(5000);
            listenForQuit(server);
            server.start();   // returns once stop() has closed the server socket
        } catch (IOException | IllegalStateException e) {
            System.err.println("SpaceportServer failed to start: " + e.getMessage());
        }
    }

    private static Path chooseDataFolder() {
        return Files.isRegularFile(SAVED_DATA_FOLDER.resolve("transports.csv")) ? SAVED_DATA_FOLDER : SAMPLE_DATA_FOLDER;
    }

    private static void listenForQuit(SpaceportServer server) {
        Thread console = new Thread(() -> {
            System.out.println("Type 'quit' to shut down the server and save its data.");
            Scanner in = new Scanner(System.in);
            while (in.hasNextLine()) {
                if (in.nextLine().trim().equalsIgnoreCase("quit")) {
                    server.stop();
                    return;
                }
            }
        }, "ServerConsole");
        console.start();
    }

    public void start() throws IOException {
        synchronized (lifecycleLock) {
            if (stopped) {
                return;
            }
            serverSocket = new ServerSocket(port);
            int maxClientThreads = 10;
            threadPool = Executors.newFixedThreadPool(maxClientThreads);
            running = true;
            departureScheduler.start();
        }
        System.out.println("Spaceport Server started on port : " + port);
        acceptConnections();
    }

    public void stop() {
        synchronized (lifecycleLock) {
            if (stopped) {
                return;
            }
            stopped = true;
            running = false;
            try {
                if (serverSocket != null) {
                    serverSocket.close();
                }
            } catch (IOException e) {
                System.out.println("Error closing server socket");
            }
        }
        System.out.println("\nSpaceport Server shutting down...");

        departureScheduler.stopAndWait();

        List<ConnectionHandler> open;
        synchronized (this) {
            open = new ArrayList<>(connections);
        }
        for (ConnectionHandler conn : open) {
            conn.disconnect();
        }
        if (threadPool != null) {
            threadPool.shutdown();
            long deadline = System.currentTimeMillis() + 5000;
            while (!threadPool.isTerminated() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }

        if (saveFolder != null) {
            try {
                dataManager.saveSystemData(saveFolder, transportService, dockingService, maintenanceService);
                System.out.println("Saved system data to " + saveFolder.toAbsolutePath());
            } catch (IOException e) {
                System.err.println("Failed to save system data: " + e.getMessage());
            }
        }

        notificationService.shutdown();
    }

    private void acceptConnections() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                ConnectionHandler conn = new ConnectionHandler(socket, this);
                threadPool.submit(conn);
            } catch (IOException e) {
                if (running) {
                    System.out.println("Error accepting client connection: " + e.getMessage());
                }
            }
        }
    }

    Response handleRequest(Request request) {
        // Process request through appropriate service
        RequestType eventType = request.getEventType();
        System.out.println("Received request: " + eventType);
        Response response = switch (eventType.getGroup()) {
            case CARGO -> cargoService.handleRequest(request);
            case DOCKING_BAYS -> dockingService.handleRequest(request);
            case MAINTENANCE -> maintenanceService.handleRequest(request);
            case TRANSPORTS -> transportService.handleRequest(request);
            case CONNECTIONS -> handleConnectionRequest(request);
            case EVENT_LOG -> handleEventLogRequest(request);
            default -> new Response(false, "Unsupported operation.", null);
        };

        // generate notification and log event if successful
        if (response.isSuccessful() && eventType.generatesEvent()) {
            eventManager.createEvent(request, response);
        }
        return response;
    }

    private Response handleConnectionRequest(Request request) {
        if (request.getEventType() == RequestType.CONNECTED_USERS_VIEWED) {
            if (!(request.getUser() instanceof Administrator)) {
                return new Response(false, "Unauthorised operation.", null);
            }
            return new Response(true, "Connected users retrieved successfully.", getConnectedUsers(), request.getEventType());
        }
        return new Response(false, "Unsupported connection operation.", null);
    }

    private Response handleEventLogRequest(Request request) {
        if (request.getEventType() != RequestType.EVENT_LOG_VIEWED) {
            return new Response(false, "Unsupported event log operation.", null);
        }
        DateTimeFormatter timeFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
        String format = "%-19s  %-30s  %-12s  %s%n";
        StringBuilder table = new StringBuilder();
        table.append(String.format(format, "TIME", "EVENT", "USER", "DETAILS"));

        List<Event> history = eventLog.getEventHistory(null);
        for (Event event : history) {
            String user = event.getUser() == null ? "system" : event.getUser().getUsername();
            StringBuilder details = new StringBuilder();
            for (Map.Entry<String, String> id : event.getAssociatedIDs().entrySet()) {
                if (details.length() > 0) {
                    details.append(", ");
                }
                details.append(id.getKey()).append(": ").append(id.getValue());
            }
            table.append(String.format(format, event.getTimestamp().format(timeFormat),
                    event.getEventType().getDisplayName(), user, details));
        }
        return new Response(true, history.size() + " events.", table.toString(), RequestType.EVENT_LOG_VIEWED);
    }

    synchronized void registerConnection(ConnectionHandler conn) {
        connections.add(conn);

        // log user connected
        User user = conn.getUser();
        RequestType eventType = user.getRole() == UserRole.ADMINISTRATOR ? RequestType.ADMIN_CONNECTED : RequestType.CLIENT_CONNECTED;
        eventManager.createConnectionEvent(eventType, user);
    }

    synchronized void unregisterConnection(ConnectionHandler conn) {
        if (connections.remove(conn)) {
            User user = conn.getUser();
            if (user != null) {
                RequestType eventType = user.getRole() == UserRole.ADMINISTRATOR ? RequestType.ADMIN_DISCONNECTED : RequestType.CLIENT_DISCONNECTED;

                // log user disconnected
                eventManager.createConnectionEvent(eventType, user);
            }
        }
    }

    private synchronized List<User> getConnectedUsers() {
        return new ArrayList<>(connections.stream()
                .map(ConnectionHandler::getUser)
                .toList());
    } 

    public synchronized void broadcastNotification(Notification notification) {
        for (ConnectionHandler conn : connections) {
            conn.sendNotification(notification);
        }
    }
}
