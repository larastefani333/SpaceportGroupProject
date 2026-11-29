package service;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import communication.Request;
import communication.Response;
import model.MaintenanceTeam;
import model.Transport;
import model.Administrator;
import model.MaintenanceTeamStatus;
import model.TransportState;

public class MaintenanceService implements Service {

    private final TransportService transportService;
    private final List<MaintenanceTeam> teams = new ArrayList<>();

    public MaintenanceService(TransportService transportService) {
        this.transportService = transportService;
    }

    @Override
    public Response handleRequest(Request request) {
        // validate request
        if (request == null || request.getEventType() == null || request.getParameters() == null || request.getUser() == null){
            return new Response(false, "Invalid maintenance request", null);
        }

        Map<String, Object> params = request.getParameters();

        switch (request.getEventType()) {
            case MAINTENANCE_ASSIGNED: {
                // retrieve transport and team ids
                String transportID = getID(params, "transportID");
                String teamID = getID(params, "teamID");

                //find transport & team
                Transport transport = transportService.getTransport(transportID);
                MaintenanceTeam team = getTeam(teamID);

                if (transport == null){
                    return new Response(false, "Transport not found", null);
                }

                if (team == null){
                    return new Response(false, "Maintenance Team not found", null);
                }

                //attempt assignment
                if (assignTeam(transport, team)){
                    return new Response(true, "Team " + teamID + " assigned to transport " + transportID + ".", null);
                }

                return new Response(false, "Unable to assign maintenance team", null);
            }

            case MAINTENANCE_COMPLETED: {
                //find transport
                String transportID = getID(params, "transportID");
                Transport transport = transportService.getTransport(transportID);

                if (transport == null){
                    return new Response(false, "Transport not found", null);
                }

                //attempt to complete maintenance
                if (completeMaintenance(transport)){
                    return new Response(true, "Maintenance completed for transport " + transportID + ".", null);
                }
                return new Response(false, "Unable to complete maintenance", null);
            }

            case MAINTENANCE_DECOMMISSIONED: {
                //check admin permissions
                if (!(request.getUser() instanceof Administrator)) {
                    return new Response(false, "Unauthorised operation", null);
                }
                String teamID = getID(params, "teamID");

                //attempt to deactivate team
                if (deactivateTeam(teamID)){
                    return new Response(true, "Maintenance team " + teamID + " deactivated", null);
                }

                return new Response(false, "Unable to deactivate maintenance team", null);
            }

            default:
                return new Response(false, "Invalid maintenance operation", null);
        }
    }

    private String getID(Map<String, Object> params, String key){
        //retrieve and validate id
        Object value = params.get(key);

        if (!(value instanceof String)){
            return null;
        }

        String id = ((String) value).trim();

        if (id.isEmpty()){
            return null;
        }
        return id;
    }

    public synchronized Boolean assignTeam(Transport transport, MaintenanceTeam team) {
        // validate assignment
        if (!validateAssignment(transport, team)) {
            return false;
        }

        //link team and transport
        transport.setMaintenanceTeam(team);
        team.setAssignedTransport(transport);

        //update statuses
        transport.setState(TransportState.SERVICING);
        team.setStatus(MaintenanceTeamStatus.BUSY);

        return true;
    }

    public synchronized Boolean completeMaintenance(Transport transport) {
        // check transport exists and is being serviced
        if (transport == null || transport.getState() != TransportState.SERVICING) {
            return false;
        }

        //get assigned team
        MaintenanceTeam team = transport.getMaintenanceTeam();

        //check team exists
        if (team == null) {
            return false;
        }

        // check team's registered & assignment valid
        if (!teams.contains(team) || team.getAssignedTransport() != transport || team.getStatus() != MaintenanceTeamStatus.BUSY) {
            return false;
        }

        //remove assignment
        transport.setMaintenanceTeam(null);
        team.setAssignedTransport(null);

        //update statuses
        transport.setState(TransportState.READY);
        team.setStatus(MaintenanceTeamStatus.AVAILABLE);

        return true;
    }

    public synchronized Boolean validateAssignment(Transport transport, MaintenanceTeam team) {
        // check transport & team exist
        if (transport == null || team == null) {
            return false;
        }
        //check team's registered
        if (!teams.contains(team)) {
            return false;
        }

        //check team's available
        if (team.getStatus() != MaintenanceTeamStatus.AVAILABLE) {
            return false;
        }

        //check if transport is docked
        if (transport.getState() != TransportState.DOCKED) {
            return false;
        }

        //check they aren't already assigned
        if (transport.getMaintenanceTeam() != null || team.getAssignedTransport() != null) {
            return false;
        }
        return true;
    }

    public synchronized List<MaintenanceTeam> getTeams() {
        //return a copy of registered teams
        return new ArrayList<>(teams);
    }

    public synchronized MaintenanceTeam getTeam(String teamID) {
        // find matching maintenance team
        if (teamID == null){
            return null;
        }
        for (MaintenanceTeam team : teams) {
            if (team.getTeamID().equals(teamID)) {
                return team;
            }
        }

        // team not found
        return null;
    }

    public synchronized boolean registerTeam(String teamID) {
        // validate teamid
        if (teamID == null || teamID.isBlank()) {
            return false;
        }

        //check for duplicate teamid
        for (MaintenanceTeam team : teams) {
            if (team.getTeamID().equals(teamID)) {
                return false;
            }
        }

        // register team
        MaintenanceTeam team = new MaintenanceTeam(teamID);
        teams.add(team);

        return true;

    }

    public synchronized boolean activateTeam(String teamID) {
        //find matching team
        for (MaintenanceTeam team : teams) {
            if (team.getTeamID().equals(teamID)) {
                //only activate teams that r inactive
                if (team.getStatus() != MaintenanceTeamStatus.INACTIVE) {
                    return false;
                }

                team.setStatus(MaintenanceTeamStatus.AVAILABLE);
                return true;

            }
        }

        //team not found
        return false;

    }

    public synchronized boolean deactivateTeam(String teamID) {
        //find team
        for (MaintenanceTeam team : teams) {
            if (team.getTeamID().equals(teamID)) {

                //deactivate available team -- assuming can only be deactivated only when available
                if (team.getStatus() != MaintenanceTeamStatus.AVAILABLE) {
                    return false;
                }

                team.setStatus(MaintenanceTeamStatus.INACTIVE);

                return true;
            }
        }
        //team doesnt exist
        return false;
    }
}
