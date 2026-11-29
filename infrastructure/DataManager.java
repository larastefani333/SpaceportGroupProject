package infrastructure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import model.DockingBay;
import model.DockingBayStatus;
import model.MaintenanceTeam;
import model.MaintenanceTeamStatus;
import model.Transport;
import model.TransportState;
import service.DockingService;
import service.MaintenanceService;
import service.TransportService;

/**
 * Loads the spaceport's data from CSV files at startup.
 *
 * Expected files (no header row; blank lines and lines starting with # are ignored):
 *   transports.csv  : transportID,state,bayID,teamID,maxCargoCapacity,currentCargo,scheduledDeparture
 *   docking.csv     : bayID,status,transportID
 *   maintenance.csv : teamID,status,transportID
 *
 * Loading is all-or-nothing: every file is read and every link between transports, bays and teams is
 * checked before anything is given to the services, so a bad file never leaves the system half-loaded.
 */
public class DataManager {

    private static final String TRANSPORTS_FILE = "transports.csv";
    private static final String DOCKING_FILE = "docking.csv";
    private static final String MAINTENANCE_FILE = "maintenance.csv";

    /**
     * Reads the three CSV files in the given folder and adds their contents to the services.
     *
     * @param folder folder containing transports.csv, docking.csv and maintenance.csv
     * @throws IOException if a file cannot be read
     * @throws IllegalStateException if the data is invalid or the records are not consistent with each other
     */
    public void loadSystemData(Path folder, TransportService transportService,
                               DockingService dockingService, MaintenanceService maintenanceService) throws IOException {

        Map<String, String[]> transportRows = readRows(folder.resolve(TRANSPORTS_FILE), 7);
        Map<String, String[]> bayRows = readRows(folder.resolve(DOCKING_FILE), 3);
        Map<String, String[]> teamRows = readRows(folder.resolve(MAINTENANCE_FILE), 3);

        // 1) Build the objects on their own, without links.
        Map<String, Transport> transports = new LinkedHashMap<>();
        for (String[] row : transportRows.values()) {
            transports.put(key(row[0]), buildTransport(row));
        }
        Map<String, DockingBay> bays = new LinkedHashMap<>();
        for (String[] row : bayRows.values()) {
            DockingBay bay = new DockingBay(row[0]);
            bay.setStatus(parseEnum(DockingBayStatus.class, row[1], DOCKING_FILE, row[0]));
            bays.put(key(row[0]), bay);
        }
        Map<String, MaintenanceTeam> teams = new LinkedHashMap<>();
        for (String[] row : teamRows.values()) {
            MaintenanceTeam team = new MaintenanceTeam(row[0]);
            team.setStatus(parseEnum(MaintenanceTeamStatus.class, row[1], MAINTENANCE_FILE, row[0]));
            teams.put(key(row[0]), team);
        }

        // 2) Check that the three files agree with each other, then link both sides of every relationship.
        for (String[] row : transportRows.values()) {
            Transport transport = transports.get(key(row[0]));
            linkBay(transport, row[2], bays, bayRows);
            linkTeam(transport, row[3], teams, teamRows);
        }
        checkNothingPointsAtMissingTransports(bayRows, transportRows, DOCKING_FILE);
        checkNothingPointsAtMissingTransports(teamRows, transportRows, MAINTENANCE_FILE);
        checkBayStatuses(bays.values());
        checkTeamStatuses(teams.values());

        // 3) Everything is valid, so hand the objects to the services.
        //    This runs before the server starts accepting clients, so no other thread can see a half-loaded system.
        for (Transport transport : transports.values()) {
            if (!transportService.loadTransport(transport)) {
                throw invalid("transport " + transport.getTransportID() + " is already in the system.");
            }
        }
        for (DockingBay bay : bays.values()) {
            if (!dockingService.addBay(bay)) {
                throw invalid("docking bay " + bay.getBayID() + " is already in the system.");
            }
        }
        for (MaintenanceTeam team : teams.values()) {
            if (!maintenanceService.addTeam(team)) {
                throw invalid("maintenance team " + team.getTeamID() + " is already in the system.");
            }
        }
    }

    public void saveSystemData() {
        // TODO: save transports, bays, teams and the event log on clean shutdown.
    }

    /**
     * Reads a CSV file into rows keyed by their ID (the first column).
     * Rejects rows with the wrong number of columns, blank IDs and duplicate IDs.
     */
    private Map<String, String[]> readRows(Path file, int columns) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Data file not found: " + file.toAbsolutePath());
        }
        Map<String, String[]> rows = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).replace("\uFEFF", "").trim();   // ignore a byte-order mark if Excel added one
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] values = line.split(",", -1);   // -1 keeps empty trailing columns
            if (values.length != columns) {
                throw invalid(file.getFileName() + " line " + (i + 1) + ": expected " + columns
                        + " values but found " + values.length + ".");
            }
            for (int v = 0; v < values.length; v++) {
                values[v] = values[v].trim();
            }
            if (values[0].isEmpty()) {
                throw invalid(file.getFileName() + " line " + (i + 1) + ": the ID is missing.");
            }
            if (rows.putIfAbsent(key(values[0]), values) != null) {
                throw invalid(file.getFileName() + " line " + (i + 1) + ": duplicate ID " + values[0] + ".");
            }
        }
        return rows;
    }

    private Transport buildTransport(String[] row) {
        String id = row[0];
        TransportState state = parseEnum(TransportState.class, row[1], TRANSPORTS_FILE, id);
        int capacity = parseInt(row[4], "capacity", id);
        int cargo = parseInt(row[5], "current cargo", id);
        LocalDateTime departure;
        try {
            departure = LocalDateTime.parse(row[6]);
        } catch (DateTimeParseException e) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": departure time '" + row[6] + "' is not a valid date and time.");
        }
        if (capacity <= 0) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": capacity must be greater than zero.");
        }
        if (cargo < 0 || cargo > capacity) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": cargo " + cargo + " is not between 0 and " + capacity + ".");
        }

        Transport transport = new Transport(id, departure, capacity);
        transport.setState(state);
        transport.setCurrentCargo(cargo);
        return transport;
    }

    /** A transport has a bay exactly when it is DOCKED, SERVICING or READY, and that bay must list it back. */
    private void linkBay(Transport transport, String bayId, Map<String, DockingBay> bays, Map<String, String[]> bayRows) {
        String id = transport.getTransportID();
        TransportState state = transport.getState();
        boolean needsBay = state == TransportState.DOCKED || state == TransportState.SERVICING || state == TransportState.READY;

        if (bayId.isEmpty()) {
            if (needsBay) {
                throw invalid(TRANSPORTS_FILE + " " + id + ": a " + state + " transport must have a docking bay.");
            }
            return;
        }
        if (!needsBay) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": a " + state + " transport cannot have a docking bay.");
        }
        DockingBay bay = bays.get(key(bayId));
        if (bay == null) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": docking bay " + bayId + " does not exist.");
        }
        String bayTransport = bayRows.get(key(bayId))[2];
        if (!key(bayTransport).equals(key(id))) {
            throw invalid(DOCKING_FILE + " " + bay.getBayID() + " should hold " + id + " but lists '" + bayTransport + "'.");
        }
        transport.setDockingBay(bay);
        bay.setAssignedTransport(transport);
    }

    /** A transport has a team exactly when it is SERVICING, and that team must list it back. */
    private void linkTeam(Transport transport, String teamId, Map<String, MaintenanceTeam> teams, Map<String, String[]> teamRows) {
        String id = transport.getTransportID();
        boolean needsTeam = transport.getState() == TransportState.SERVICING;

        if (teamId.isEmpty()) {
            if (needsTeam) {
                throw invalid(TRANSPORTS_FILE + " " + id + ": a SERVICING transport must have a maintenance team.");
            }
            return;
        }
        if (!needsTeam) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": only a SERVICING transport can have a maintenance team.");
        }
        MaintenanceTeam team = teams.get(key(teamId));
        if (team == null) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": maintenance team " + teamId + " does not exist.");
        }
        String teamTransport = teamRows.get(key(teamId))[2];
        if (!key(teamTransport).equals(key(id))) {
            throw invalid(MAINTENANCE_FILE + " " + team.getTeamID() + " should be servicing " + id
                    + " but lists '" + teamTransport + "'.");
        }
        transport.setMaintenanceTeam(team);
        team.setAssignedTransport(transport);
    }

    /** Every transport named in docking.csv or maintenance.csv must exist in transports.csv. */
    private void checkNothingPointsAtMissingTransports(Map<String, String[]> rows, Map<String, String[]> transportRows, String file) {
        for (String[] row : rows.values()) {
            if (!row[2].isEmpty() && !transportRows.containsKey(key(row[2]))) {
                throw invalid(file + " " + row[0] + ": transport " + row[2] + " does not exist.");
            }
        }
    }

    /** After linking, a bay is OCCUPIED exactly when it holds a transport. */
    private void checkBayStatuses(Iterable<DockingBay> bays) {
        for (DockingBay bay : bays) {
            boolean holdsTransport = bay.getAssignedTransport() != null;
            boolean occupied = bay.getStatus() == DockingBayStatus.OCCUPIED;
            if (holdsTransport != occupied) {
                throw invalid(DOCKING_FILE + " " + bay.getBayID() + ": status " + bay.getStatus()
                        + (holdsTransport ? " but it holds a transport." : " but no transport is docked there."));
            }
        }
    }

    /** After linking, a team is BUSY exactly when it is servicing a transport. */
    private void checkTeamStatuses(Iterable<MaintenanceTeam> teams) {
        for (MaintenanceTeam team : teams) {
            boolean hasTransport = team.getAssignedTransport() != null;
            boolean busy = team.getStatus() == MaintenanceTeamStatus.BUSY;
            if (hasTransport != busy) {
                throw invalid(MAINTENANCE_FILE + " " + team.getTeamID() + ": status " + team.getStatus()
                        + (hasTransport ? " but it is servicing a transport." : " but it is not servicing any transport."));
            }
        }
    }

    private <E extends Enum<E>> E parseEnum(Class<E> type, String value, String file, String id) {
        try {
            return Enum.valueOf(type, value.toUpperCase());
        } catch (IllegalArgumentException e) {
            throw invalid(file + " " + id + ": '" + value + "' is not a valid " + type.getSimpleName() + ".");
        }
    }

    private int parseInt(String value, String field, String id) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw invalid(TRANSPORTS_FILE + " " + id + ": " + field + " '" + value + "' is not a whole number.");
        }
    }

    /** IDs are matched ignoring case, the same as the services do. */
    private String key(String id) {
        return id.trim().toLowerCase();
    }

    private IllegalStateException invalid(String message) {
        return new IllegalStateException("Invalid sample data - " + message);
    }
}