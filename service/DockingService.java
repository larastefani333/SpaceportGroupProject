package service;

import communication.Request;
import communication.Response;
import model.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


public class DockingService implements Service {

    private final TransportService transportService;
    private final List<DockingBay> bays = new ArrayList<>();

    public DockingService(TransportService transportService) {
        this.transportService = transportService;
    }

    @Override
    public Response handleRequest(Request request) {
        Map<String, Object> params = request.getParameters();

        return switch (request.getEventType()) {
            case BAY_ALLOCATED -> handleAssignBay(params);
            case BAY_EXCHANGED -> handleExchangeBay(params);
            case BAY_CLOSED, BAY_OPENED -> {
                if (!(request.getUser() instanceof Administrator)) {
                    yield new Response(false, "Unauthorised operation: only administrators can close or reopen bays.", null);
                }
                yield request.getEventType() == RequestType.BAY_CLOSED ? handleCloseBay(params) : handleOpenBay(params);
            }
            case BAYS_VIEWED -> handleViewBays();
            default -> new Response(false, "DockingService cannot handle " + request.getEventType() + ".", null);
        };
    }

    public boolean addBay(DockingBay bay) {
        if (bay == null || bay.getBayID() == null || bay.getBayID().isBlank()) {
            return false;
        }

        synchronized (bays) {
            if (getBay(bay.getBayID()) != null) {
                return false;
            }
            bays.add(bay);
        }
        return true;
    }

    public DockingBay getBay(String bayId) {
        if (bayId == null || bayId.isBlank()) {
            return null;
        }
        String id = bayId.trim();
        synchronized (bays) {
            for (DockingBay bay : bays) {
                if (bay.getBayID().equalsIgnoreCase(id)) {
                    return bay;
                }
            }
        }
        return null;
    }

    public List<DockingBay> getBays() {
        synchronized (bays) {
            return new ArrayList<>(bays);
        }
    }

    public boolean assignBay(Transport transport, DockingBay bay) {
        if (transport == null || bay == null) {
            return false;
        }

        synchronized (transport) {
            synchronized (bay) {
                if (!validateAssignment(transport, bay)) {
                    return false;
                }
                bay.setAssignedTransport(transport);
                bay.setStatus(DockingBayStatus.OCCUPIED);
                transport.setDockingBay(bay);
                transport.setState(TransportState.DOCKED);
            }
        }
        return true;
    }

    public Boolean validateAssignment(Transport transport, DockingBay bay) {
        if (transport == null || bay == null) {
            return false;
        }
        if (transport.getState() != TransportState.WAITING || transport.getDockingBay() != null) {
            return false;
        }
        return bay.getStatus() == DockingBayStatus.AVAILABLE && bay.getAssignedTransport() == null;
    }

    public DockingBay[] exchangeBay(Transport transport1, Transport transport2) {
        if (transport1 == null || transport2 == null || transport1 == transport2) {
            return null;
        }

        Transport firstTransport = transport1;
        Transport secondTransport = transport2;
        if (transport2.getTransportID().compareTo(transport1.getTransportID()) < 0) {
            firstTransport = transport2;
            secondTransport = transport1;
        }

        synchronized (firstTransport) {
            synchronized (secondTransport) {
                DockingBay bay1 = transport1.getDockingBay();
                DockingBay bay2 = transport2.getDockingBay();
                if (bay1 == null || bay2 == null || bay1 == bay2) {
                    return null;
                }

                DockingBay firstBay = bay1;
                DockingBay secondBay = bay2;
                if (bay2.getBayID().compareTo(bay1.getBayID()) < 0) {
                    firstBay = bay2;
                    secondBay = bay1;
                }

                synchronized (firstBay) {
                    synchronized (secondBay) {
                        if (!validateExchange(transport1, transport2)) {
                            return null;
                        }
                        transport1.setDockingBay(bay2);
                        bay2.setAssignedTransport(transport1);
                        transport2.setDockingBay(bay1);
                        bay1.setAssignedTransport(transport2);
                        return new DockingBay[] { bay2, bay1 };
                    }
                }
            }
        }
    }

    public boolean validateExchange(Transport transport1, Transport transport2) {
        if (transport1 == null || transport2 == null || transport1 == transport2) {
            return false;
        }

        if (!isDockedOrReady(transport1) || !isDockedOrReady(transport2)) {
            return false;
        }

        DockingBay bay1 = transport1.getDockingBay();
        DockingBay bay2 = transport2.getDockingBay();
        return bay1 != null && bay2 != null && bay1 != bay2;
    }

    public Boolean closeBay(DockingBay bay) {
        if (bay == null) {
            return false;
        }

        synchronized (bay) {
            if (bay.getStatus() != DockingBayStatus.AVAILABLE || bay.getAssignedTransport() != null) {
                return false;
            }
            bay.setStatus(DockingBayStatus.CLOSED);
        }
        return true;
    }

    public Boolean openBay(DockingBay bay) {
        if (bay == null) {
            return false;
        }

        synchronized (bay) {
            if (bay.getStatus() != DockingBayStatus.CLOSED) {
                return false;
            }
            bay.setStatus(DockingBayStatus.AVAILABLE);
        }
        return true;
    }

    public boolean processDeparture(Transport transport) {
        if (transport == null) {
            return false;
        }

        synchronized (transport) {
            if (transport.getState() != TransportState.READY) {
                return false;
            }
            LocalDateTime departure = transport.getScheduledDeparture();
            if (departure == null || departure.isAfter(LocalDateTime.now())) {
                return false;
            }

            DockingBay bay = transport.getDockingBay();
            if (bay != null) {
                synchronized (bay) {
                    bay.setAssignedTransport(null);
                    bay.setStatus(DockingBayStatus.AVAILABLE);
                }
            }
            transport.setDockingBay(null);
            transport.setState(TransportState.DEPARTED);
        }

        return true;
    }

    private Response handleAssignBay(Map<String, Object> params) {
        Transport transport = transportService.getTransport(asString(params.get("transportID")));
        if (transport == null) {
            return new Response(false, "Transport not found.", null);
        }
        DockingBay bay = getBay(asString(params.get("bayID")));
        if (bay == null) {
            return new Response(false, "Docking bay not found.", null);
        }
        if (assignBay(transport, bay)) {
            return new Response(true, "Transport " + transport.getTransportID() + " docked at bay "
                    + bay.getBayID() + ".", null);
        }
        return new Response(false, "Allocation failed. The transport must be WAITING without a bay, and bay "
                + bay.getBayID() + " must be AVAILABLE.", null);
    }

    private Response handleExchangeBay(Map<String, Object> params) {
        Transport first = transportService.getTransport(asString(params.get("firstTransportID")));
        Transport second = transportService.getTransport(asString(params.get("secondTransportID")));
        if (first == null || second == null) {
            return new Response(false, "One or both transports not found.", null);
        }
        if (first == second) {
            return new Response(false, "The two transports must be different.", null);
        }
        DockingBay[] newBays = exchangeBay(first, second);
        if (newBays != null) {
            return new Response(true, "Bays exchanged: " + first.getTransportID() + " is now at bay "
                    + newBays[0].getBayID() + " and " + second.getTransportID() + " is now at bay "
                    + newBays[1].getBayID() + ".", null);
        }
        return new Response(false, "Exchange failed. Both transports must be DOCKED or READY and in different bays.", null);
    }

    private Response handleCloseBay(Map<String, Object> params) {
        DockingBay bay = getBay(asString(params.get("bayID")));
        if (bay == null) {
            return new Response(false, "Docking bay not found.", null);
        }
        if (closeBay(bay)) {
            return new Response(true, "Bay " + bay.getBayID() + " closed.", null);
        }
        return new Response(false, "Bay " + bay.getBayID() + " can only be closed when it is empty and available.", null);
    }

    private Response handleOpenBay(Map<String, Object> params) {
        DockingBay bay = getBay(asString(params.get("bayID")));
        if (bay == null) {
            return new Response(false, "Docking bay not found.", null);
        }
        if (openBay(bay)) {
            return new Response(true, "Bay " + bay.getBayID() + " reopened.", null);
        }
        return new Response(false, "Bay " + bay.getBayID() + " can only be reopened when it is closed.", null);
    }

    private Response handleViewBays() {
        String format = "%-8s %-10s %s%n";
        StringBuilder table = new StringBuilder();
        table.append(String.format(format, "BAY", "STATUS", "TRANSPORT"));

        List<DockingBay> snapshot = getBays();
        for (DockingBay bay : snapshot) {
            synchronized (bay) {
                Transport transport = bay.getAssignedTransport();
                table.append(String.format(format, bay.getBayID(), bay.getStatus(),
                        transport == null ? "-" : transport.getTransportID()));
            }
        }
        return new Response(true, snapshot.size() + " docking bays.", table.toString(), RequestType.BAYS_VIEWED);
    }

    private boolean isDockedOrReady(Transport transport) {
        TransportState state = transport.getState();
        return state == TransportState.DOCKED || state == TransportState.READY;
    }

    private String asString(Object value) {
        return value == null ? null : value.toString();
    }
}