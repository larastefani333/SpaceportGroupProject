package service;

import communication.Request;
import communication.Response;
import model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 1) Manages maintenance teams: assigning a team to a docked transport, completing maintenance, and decommissioning teams.
 * 2) Assigning a team moves the transport from DOCKED to SERVICING; completing maintenance moves it to READY and frees the team. A team services only one transport at a time.
 * 3) Thread safety: each operation locks only the transport and team it uses, and checks and changes them while holding those locks, so operations on different teams can run in parallel.
 * 4) Deadlock avoidance: locks are always taken in the same order as the rest of the system, the transport before the team.
 */
public class MaintenanceService implements Service {

    private final TransportService transportService;
    private final List<MaintenanceTeam> teams = new ArrayList<>();

    public MaintenanceService(TransportService transportService) {
        this.transportService = transportService;
    }

    /**
     * Processes maintenance request from a client and returns the result.
     *
     * @param request
     * @return a response with either success message or failure message
     */
    @Override
    public Response handleRequest(Request request) {
        Map<String, Object> params = request.getParameters();

        return switch (request.getEventType()) {
            case MAINTENANCE_ASSIGNED -> handleAssignTeam(params);
            case MAINTENANCE_COMPLETED -> handleCompleteMaintenance(params);
            case MAINTENANCE_DECOMMISSIONED -> {
                if (!(request.getUser() instanceof Administrator)) {
                    yield new Response(false, "Unauthorised operation: only administrators can decommission teams.", null);
                }
                yield handleDecommissionTeam(params);
            }
            case MAINTENANCE_TEAMS_VIEWED -> handleViewTeams();
            default -> new Response(false, "MaintenanceService cannot handle " + request.getEventType() + ".", null);
        };
    }

    /**
     * Creates a new AVAILABLE team with the given ID, provided the ID is present and not already in use.
     *
     * @param teamID
     * @return boolean indicating if operation was successful.
     */
    public boolean registerTeam(String teamID) {
        String id = readId(teamID);
        if (id == null) {
            return false;
        }

        // Check and add in one locked step, so two teams with the same ID can't both be registered.
        synchronized (teams) {
            if (getTeam(id) != null) {
                return false;
            }
            teams.add(new MaintenanceTeam(id));
        }
        return true;
    }

    /**
     * Adds an existing team, keeping its status (used when loading data), provided its ID is present and not already in use.
     *
     * @param team
     * @return boolean indicating if operation was successful.
     */
    public boolean addTeam(MaintenanceTeam team) {
        if (team == null || readId(team.getTeamID()) == null) {
            return false;
        }

        synchronized (teams) {
            if (getTeam(team.getTeamID()) != null) {
                return false;
            }
            teams.add(team);
        }
        return true;
    }

    /**
     * Looks up a maintenance team by its ID (case-insensitive).
     *
     * @param teamID
     * @return team if found, null if not.
     */
    public MaintenanceTeam getTeam(String teamID) {
        String id = readId(teamID);
        if (id == null) {
            return null;
        }

        synchronized (teams) {
            for (MaintenanceTeam team : teams) {
                if (team.getTeamID().equalsIgnoreCase(id)) {
                    return team;
                }
            }
        }
        return null;
    }

    /**
     * @return a copy of the team list, so callers can loop over it without holding the lock on the team list.
     */
    public List<MaintenanceTeam> getTeams() {
        synchronized (teams) {
            return new ArrayList<>(teams);
        }
    }

    /**
     * Assigns a team to a transport, provided the transport is DOCKED without a team and the team is AVAILABLE. The transport becomes SERVICING and the team BUSY.
     *
     * @param transport
     * @param team
     * @return boolean indicating if operation was successful.
     */
    public boolean assignTeam(Transport transport, MaintenanceTeam team) {
        if (transport == null || team == null) {
            return false;
        }

        // Lock order: transport, then team. Holding both means two terminals can't assign teams to the same
        // transport, the same team can't be given to two transports, and it can't be decommissioned part-way through.
        synchronized (transport) {
            synchronized (team) {
                if (!validateAssignment(transport, team)) {
                    return false;
                }
                transport.setMaintenanceTeam(team);
                team.setAssignedTransport(transport);
                transport.setState(TransportState.SERVICING);
                team.setStatus(MaintenanceTeamStatus.BUSY);
            }
        }
        return true;
    }

    /**
     * Checks that a team can be assigned: the transport is DOCKED with no team, and the team is AVAILABLE with no transport.
     * Must be called while holding the locks on both the transport and the team.
     *
     * @param transport
     * @param team
     * @return boolean indicating if assignment can occur.
     */
    public boolean validateAssignment(Transport transport, MaintenanceTeam team) {
        if (transport == null || team == null) {
            return false;
        }
        if (transport.getState() != TransportState.DOCKED || transport.getMaintenanceTeam() != null) {
            return false;
        }
        return team.getStatus() == MaintenanceTeamStatus.AVAILABLE && team.getAssignedTransport() == null;
    }

    /**
     * Completes maintenance on a transport, provided it is SERVICING. The transport becomes READY and its team AVAILABLE again.
     *
     * @param transport
     * @return boolean indicating if operation was successful.
     */
    public boolean completeMaintenance(Transport transport) {
        if (transport == null) {
            return false;
        }

        // Lock the transport first, then read its team: the team can only be read reliably once the transport is locked.
        synchronized (transport) {
            MaintenanceTeam team = transport.getMaintenanceTeam();
            if (team == null) {
                return false;
            }
            synchronized (team) {
                if (!validateCompletion(transport, team)) {
                    return false;
                }
                transport.setMaintenanceTeam(null);
                team.setAssignedTransport(null);
                transport.setState(TransportState.READY);
                team.setStatus(MaintenanceTeamStatus.AVAILABLE);
            }
        }
        return true;
    }

    /**
     * Checks that maintenance can be completed: the transport is SERVICING, the transport and team point at each other, and the team is BUSY.
     * Must be called while holding the locks on both the transport and the team.
     *
     * @param transport
     * @param team
     * @return boolean indicating if completion can occur.
     */
    public boolean validateCompletion(Transport transport, MaintenanceTeam team) {
        if (transport == null || team == null) {
            return false;
        }
        if (transport.getState() != TransportState.SERVICING || transport.getMaintenanceTeam() != team) {
            return false;
        }
        return team.getAssignedTransport() == transport && team.getStatus() == MaintenanceTeamStatus.BUSY;
    }

    /**
     * Decommissions a team, provided it is AVAILABLE. The team becomes INACTIVE and stays in the system, but can no longer be assigned.
     *
     * @param team
     * @return boolean indicating if operation was successful.
     */
    public boolean decommissionTeam(MaintenanceTeam team) {
        if (team == null) {
            return false;
        }

        // Locking the team means it can't be assigned while it is being decommissioned, or decommissioned while it is being assigned.
        synchronized (team) {
            if (team.getStatus() != MaintenanceTeamStatus.AVAILABLE || team.getAssignedTransport() != null) {
                return false;
            }
            team.setStatus(MaintenanceTeamStatus.INACTIVE);
        }
        return true;
    }

    /**
     * Finds the transport and team named in the request and assigns the team.
     *
     * @param params
     * @return response indicating whether operation was successful.
     */
    private Response handleAssignTeam(Map<String, Object> params) {
        Transport transport = transportService.getTransport(readId(params.get("transportID")));
        if (transport == null) {
            return new Response(false, "Transport not found.", null);
        }
        MaintenanceTeam team = getTeam(readId(params.get("teamID")));
        if (team == null) {
            return new Response(false, "Maintenance team not found.", null);
        }
        if (assignTeam(transport, team)) {
            return new Response(true, "Team " + team.getTeamID() + " is now servicing transport "
                    + transport.getTransportID() + ".", null);
        }
        return new Response(false, "Assignment failed. The transport must be DOCKED without a team, and team "
                + team.getTeamID() + " must be AVAILABLE.", null);
    }

    /**
     * Finds the transport named in the request and completes its maintenance.
     *
     * @param params
     * @return response indicating whether operation was successful.
     */
    private Response handleCompleteMaintenance(Map<String, Object> params) {
        Transport transport = transportService.getTransport(readId(params.get("transportID")));
        if (transport == null) {
            return new Response(false, "Transport not found.", null);
        }
        if (completeMaintenance(transport)) {
            return new Response(true, "Maintenance complete: transport " + transport.getTransportID()
                    + " is now READY.", null);
        }
        return new Response(false, "Completion failed. The transport must be SERVICING with a team assigned.", null);
    }

    /**
     * Finds the team named in the request and decommissions it.
     *
     * @param params
     * @return response indicating whether operation was successful.
     */
    private Response handleDecommissionTeam(Map<String, Object> params) {
        MaintenanceTeam team = getTeam(readId(params.get("teamID")));
        if (team == null) {
            return new Response(false, "Maintenance team not found.", null);
        }
        if (decommissionTeam(team)) {
            return new Response(true, "Team " + team.getTeamID() + " decommissioned.", null);
        }
        return new Response(false, "Team " + team.getTeamID() + " can only be decommissioned when it is AVAILABLE.", null);
    }

    /**
     * Builds a table of every team: its ID, status and the transport it is servicing.
     * Each team is locked while its row is read, so a row is never half-updated. Only the transport's ID is read, which never
     * changes, so no transport lock is taken while holding a team lock (that would break the lock order).
     *
     * @return response containing the table.
     */
    private Response handleViewTeams() {
        String format = "%-9s %-10s %s%n";
        StringBuilder table = new StringBuilder();
        table.append(String.format(format, "TEAM", "STATUS", "TRANSPORT"));

        List<MaintenanceTeam> snapshot = getTeams();
        for (MaintenanceTeam team : snapshot) {
            synchronized (team) {
                Transport transport = team.getAssignedTransport();
                table.append(String.format(format, team.getTeamID(), team.getStatus(),
                        transport == null ? "-" : transport.getTransportID()));
            }
        }
        return new Response(true, snapshot.size() + " maintenance teams.", table.toString(),
                RequestType.MAINTENANCE_TEAMS_VIEWED);
    }

    /**
     * @param value
     * @return trimmed id, or null if it was missing or blank.
     */
    private String readId(Object value) {
        if (value == null || value.toString().isBlank()) {
            return null;
        }
        return value.toString().trim();
    }
}