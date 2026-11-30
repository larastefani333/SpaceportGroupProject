package infrastructure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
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

public class DataManager {

    private static final String TRANSPORTS_FILE = "transports.csv";
    private static final String DOCKING_FILE = "docking.csv";
    private static final String MAINTENANCE_FILE = "maintenance.csv";

    public void loadSystemData(Path folder, TransportService transportService,
                               DockingService dockingService, MaintenanceService maintenanceService) throws IOException {

        Map<String, String[]> transportRows = readRows(folder.resolve(TRANSPORTS_FILE), 7);
        Map<String, String[]> bayRows = readRows(folder.resolve(DOCKING_FILE), 3);
        Map<String, String[]> teamRows = readRows(folder.resolve(MAINTENANCE_FILE), 3);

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

        for (String[] row : transportRows.values()) {
            Transport transport = transports.get(key(row[0]));
            linkBay(transport, row[2], bays, bayRows);
            linkTeam(transport, row[3], teams, teamRows);
        }
        checkNothingPointsAtMissingTransports(bayRows, transportRows, DOCKING_FILE);
        checkNothingPointsAtMissingTransports(teamRows, transportRows, MAINTENANCE_FILE);
        checkListedTransportsAreLinked(bayRows, bays, teamRows, teams);
        checkBayStatuses(bays.values());
        checkTeamStatuses(teams.values());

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

    public void saveSystemData(Path folder, TransportService transportService,
                               DockingService dockingService, MaintenanceService maintenanceService) throws IOException {
        Files.createDirectories(folder);

        List<String> transportLines = new ArrayList<>();
        for (Transport transport : transportService.getTransports()) {
            synchronized (transport) {
                transportLines.add(String.join(",",
                        transport.getTransportID(),
                        transport.getState().name(),
                        transport.getDockingBay() == null ? "" : transport.getDockingBay().getBayID(),
                        transport.getMaintenanceTeam() == null ? "" : transport.getMaintenanceTeam().getTeamID(),
                        String.valueOf(transport.getMaxCargoCapacity()),
                        String.valueOf(transport.getCurrentCargo()),
                        transport.getScheduledDeparture().toString()));
            }
        }

        List<String> bayLines = new ArrayList<>();
        for (DockingBay bay : dockingService.getBays()) {
            synchronized (bay) {
                Transport transport = bay.getAssignedTransport();
                bayLines.add(String.join(",", bay.getBayID(), bay.getStatus().name(),
                        transport == null ? "" : transport.getTransportID()));
            }
        }

        List<String> teamLines = new ArrayList<>();
        for (MaintenanceTeam team : maintenanceService.getTeams()) {
            synchronized (team) {
                Transport transport = team.getAssignedTransport();
                teamLines.add(String.join(",", team.getTeamID(), team.getStatus().name(),
                        transport == null ? "" : transport.getTransportID()));
            }
        }

        Files.write(folder.resolve(TRANSPORTS_FILE), transportLines, StandardCharsets.UTF_8);
        Files.write(folder.resolve(DOCKING_FILE), bayLines, StandardCharsets.UTF_8);
        Files.write(folder.resolve(MAINTENANCE_FILE), teamLines, StandardCharsets.UTF_8);
    }

    private Map<String, String[]> readRows(Path file, int columns) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("Data file not found: " + file.toAbsolutePath());
        }
        Map<String, String[]> rows = new LinkedHashMap<>();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).replace("\uFEFF", "").trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] values = line.split(",", -1);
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

    private void checkNothingPointsAtMissingTransports(Map<String, String[]> rows, Map<String, String[]> transportRows, String file) {
        for (String[] row : rows.values()) {
            if (!row[2].isEmpty() && !transportRows.containsKey(key(row[2]))) {
                throw invalid(file + " " + row[0] + ": transport " + row[2] + " does not exist.");
            }
        }
    }

    private void checkListedTransportsAreLinked(Map<String, String[]> bayRows, Map<String, DockingBay> bays,
                                                Map<String, String[]> teamRows, Map<String, MaintenanceTeam> teams) {
        for (String[] row : bayRows.values()) {
            if (!row[2].isEmpty() && bays.get(key(row[0])).getAssignedTransport() == null) {
                throw invalid(DOCKING_FILE + " " + row[0] + " lists transport " + row[2]
                        + ", but that transport is not docked there.");
            }
        }
        for (String[] row : teamRows.values()) {
            if (!row[2].isEmpty() && teams.get(key(row[0])).getAssignedTransport() == null) {
                throw invalid(MAINTENANCE_FILE + " " + row[0] + " lists transport " + row[2]
                        + ", but that transport is not being serviced by it.");
            }
        }
    }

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

    private String key(String id) {
        return id.trim().toLowerCase();
    }

    private IllegalStateException invalid(String message) {
        return new IllegalStateException("Invalid data - " + message);
    }
}