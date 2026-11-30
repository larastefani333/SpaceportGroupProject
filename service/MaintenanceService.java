package service;

import communication.Request;
import communication.Response;
import model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MaintenanceService implements Service {

    private final TransportService transportService;
    private final List<MaintenanceTeam> teams = new ArrayList<>();

    public MaintenanceService(TransportService transportService) {
        this.transportService = transportService;
    }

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

    public boolean registerTeam(String teamID) {
        String id = readId(teamID);
        if (id == null) {
            return false;
        }

        synchronized (teams) {
            if (getTeam(id) != null) {
                return false;
            }
            teams.add(new MaintenanceTeam(id));
        }
        return true;
    }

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

    public List<MaintenanceTeam> getTeams() {
        synchronized (teams) {
            return new ArrayList<>(teams);
        }
    }

    public boolean assignTeam(Transport transport, MaintenanceTeam team) {
        if (transport == null || team == null) {
            return false;
        }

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

    public boolean validateAssignment(Transport transport, MaintenanceTeam team) {
        if (transport == null || team == null) {
            return false;
        }
        if (transport.getState() != TransportState.DOCKED || transport.getMaintenanceTeam() != null) {
            return false;
        }
        return team.getStatus() == MaintenanceTeamStatus.AVAILABLE && team.getAssignedTransport() == null;
    }

    public boolean completeMaintenance(Transport transport) {
        if (transport == null) {
            return false;
        }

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

    public boolean validateCompletion(Transport transport, MaintenanceTeam team) {
        if (transport == null || team == null) {
            return false;
        }
        if (transport.getState() != TransportState.SERVICING || transport.getMaintenanceTeam() != team) {
            return false;
        }
        return team.getAssignedTransport() == transport && team.getStatus() == MaintenanceTeamStatus.BUSY;
    }

    public boolean decommissionTeam(MaintenanceTeam team) {
        if (team == null) {
            return false;
        }

        synchronized (team) {
            if (team.getStatus() != MaintenanceTeamStatus.AVAILABLE || team.getAssignedTransport() != null) {
                return false;
            }
            team.setStatus(MaintenanceTeamStatus.INACTIVE);
        }
        return true;
    }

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

    private String readId(Object value) {
        if (value == null || value.toString().isBlank()) {
            return null;
        }
        return value.toString().trim();
    }
}
