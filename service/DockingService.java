package service;

import communication.Request;
import communication.Response;
import model.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 1) Manages docking bays: allocating bays to waiting transports, exchanging the bays of two transports, closing and reopening bays, and releasing bays when transports depart.
 * 2) Transports and bays always point at each other: if a bay holds a transport, that transport is in that bay.
 * 3) Thread safety: each operation locks only the transport(s) and bay(s) it uses, and checks and changes them while holding those locks, so operations on different bays can run in parallel.
 * 4) Deadlock avoidance: locks are always taken in the same order, transports before bays, and when two of the same kind are needed, the lower ID first.
 */
public class DockingService implements Service {

    private final TransportService transportService;
    private final List<DockingBay> bays = new ArrayList<>();

    public DockingService(TransportService transportService) {
        this.transportService = transportService;
    }

    /**
     * Processes docking request from a client and returns the result.
     *
     * @param request
     * @return a response with either success message or failure message
     */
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

    /**
     * Adds a docking bay to the system (used when loading data), provided its ID is present and not already in use.
     *
     * @param bay
     * @return boolean indicating if operation was successful.
     */
    public boolean addBay(DockingBay bay) {
        if (bay == null || bay.getBayID() == null || bay.getBayID().isBlank()) {
            return false;
        }

        // Check and add in one locked step, so two bays with the same ID can't both be added.
        synchronized (bays) {
            if (getBay(bay.getBayID()) != null) {
                return false;
            }
            bays.add(bay);
        }
        return true;
    }

    /**
     * Looks up a docking bay by its ID (case-insensitive).
     *
     * @param bayId
     * @return docking bay if found, null if not.
     */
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

    /**
     * @return a copy of the bay list, so callers can loop over it without holding the lock on the bay list.
     */
    public List<DockingBay> getBays() {
        synchronized (bays) {
            return new ArrayList<>(bays);
        }
    }

    /**
     * Allocates a docking bay to a transport, provided the transport is WAITING and the bay is AVAILABLE. The transport becomes DOCKED and the bay OCCUPIED.
     *
     * @param transport
     * @param bay
     * @return boolean indicating if operation was successful.
     */
    public boolean assignBay(Transport transport, DockingBay bay) {
        if (transport == null || bay == null) {
            return false;
        }

        // Lock order: transport, then bay. Holding the bay's lock means two terminals can't take the same bay,
        // and an administrator can't close it part-way through the allocation.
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

    /**
     * Checks that a bay can be allocated: the transport is WAITING with no bay, and the bay is AVAILABLE with no transport.
     * Must be called while holding the locks on both the transport and the bay.
     *
     * @param transport
     * @param bay
     * @return boolean indicating if allocation can occur.
     */
    public boolean validateAssignment(Transport transport, DockingBay bay) {
        if (transport == null || bay == null) {
            return false;
        }
        if (transport.getState() != TransportState.WAITING || transport.getDockingBay() != null) {
            return false;
        }
        return bay.getStatus() == DockingBayStatus.AVAILABLE && bay.getAssignedTransport() == null;
    }

    /**
     * Swaps the docking bays of two transports, provided both are DOCKED or READY. The exchange either fully succeeds or changes nothing.
     *
     * @param transport1
     * @param transport2
     * @return the new bays of transport1 and transport2 (read while still holding the locks), or null if the exchange was not allowed.
     */
    public DockingBay[] exchangeBay(Transport transport1, Transport transport2) {
        if (transport1 == null || transport2 == null || transport1 == transport2) {
            return null;
        }

        // Lock both transports first, lower ID first, so two exchanges of the same pair in opposite orders can't deadlock.
        Transport firstTransport = transport1;
        Transport secondTransport = transport2;
        if (transport2.getTransportID().compareTo(transport1.getTransportID()) < 0) {
            firstTransport = transport2;
            secondTransport = transport1;
        }

        synchronized (firstTransport) {
            synchronized (secondTransport) {
                // The transports' bays can only be read reliably once the transports are locked.
                DockingBay bay1 = transport1.getDockingBay();
                DockingBay bay2 = transport2.getDockingBay();
                if (bay1 == null || bay2 == null || bay1 == bay2) {
                    return null;
                }

                // Then lock both bays, again lower ID first.
                DockingBay firstBay = bay1;
                DockingBay secondBay = bay2;
                if (bay2.getBayID().compareTo(bay1.getBayID()) < 0) {
                    firstBay = bay2;
                    secondBay = bay1;
                }

                synchronized (firstBay) {
                    synchronized (secondBay) {
                        // All-or-nothing: everything is checked before anything changes, and all four links change together.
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

    /**
     * Checks that two transports can exchange bays: both are DOCKED or READY and each is in a different bay.
     * Must be called while holding the locks on both transports and both bays.
     *
     * @param transport1
     * @param transport2
     * @return boolean indicating if exchange can occur.
     */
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

    /**
     * Closes a docking bay, provided it is AVAILABLE and empty.
     *
     * @param bay
     * @return boolean indicating if operation was successful.
     */
    public boolean closeBay(DockingBay bay) {
        if (bay == null) {
            return false;
        }

        // Locking the bay means it can't be allocated while it is being closed, or closed while it is being allocated.
        synchronized (bay) {
            if (bay.getStatus() != DockingBayStatus.AVAILABLE || bay.getAssignedTransport() != null) {
                return false;
            }
            bay.setStatus(DockingBayStatus.CLOSED);
        }
        return true;
    }

    /**
     * Reopens a docking bay, provided it is CLOSED.
     *
     * @param bay
     * @return boolean indicating if operation was successful.
     */
    public boolean openBay(DockingBay bay) {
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

    /**
     * Departs a transport, provided it is READY and its scheduled departure time has been reached. The transport becomes DEPARTED and its bay is released.
     * Called by the DepartureScheduler, never by a terminal.
     *
     * @param transport
     * @return boolean indicating if the transport departed. Only the call that actually departs it returns true, so each departure is recorded exactly once.
     */
    public boolean processDeparture(Transport transport) {
        if (transport == null) {
            return false;
        }

        // Lock order: transport, then its bay. The state is checked again inside the lock, because the scheduler's
        // list of ready transports is only a snapshot and a terminal may have changed the transport since.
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

    /**
     * Finds the transport and bay named in the request and allocates the bay.
     *
     * @param params
     * @return response indicating whether operation was successful.
     */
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

    /**
     * Finds the two transports named in the request and exchanges their bays.
     *
     * @param params
     * @return response indicating whether operation was successful, naming each transport's new bay.
     */
    private Response handleExchangeBay(Map<String, Object> params) {
        Transport first = transportService.getTransport(asString(params.get("firstTransportID")));
        Transport second = transportService.getTransport(asString(params.get("secondTransportID")));
        if (first == null || second == null) {
            return new Response(false, "One or both transports not found.", null);
        }
        if (first == second) {
            return new Response(false, "The two transports must be different.", null);
        }
        // The new bays come from exchangeBay itself, so the message can't be affected by a departure that happens afterwards.
        DockingBay[] newBays = exchangeBay(first, second);
        if (newBays != null) {
            return new Response(true, "Bays exchanged: " + first.getTransportID() + " is now at bay "
                    + newBays[0].getBayID() + " and " + second.getTransportID() + " is now at bay "
                    + newBays[1].getBayID() + ".", null);
        }
        return new Response(false, "Exchange failed. Both transports must be DOCKED or READY and in different bays.", null);
    }

    /**
     * Finds the bay named in the request and closes it.
     *
     * @param params
     * @return response indicating whether operation was successful.
     */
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

    /**
     * Finds the bay named in the request and reopens it.
     *
     * @param params
     * @return response indicating whether operation was successful.
     */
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

    /**
     * Builds a table of every bay: its ID, status and the transport it holds.
     * Each bay is locked while its row is read, so a row is never half-updated. Only the transport's ID is read, which never
     * changes, so no transport lock is taken while holding a bay lock (that would break the lock order).
     *
     * @return response containing the table.
     */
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

    /**
     * @param transport
     * @return true if the transport is DOCKED or READY, the two states in which bays can be exchanged.
     */
    private boolean isDockedOrReady(Transport transport) {
        TransportState state = transport.getState();
        return state == TransportState.DOCKED || state == TransportState.READY;
    }

    /**
     * @param value
     * @return the value as a String, or null if it was missing.
     */
    private String asString(Object value) {
        return value == null ? null : value.toString();
    }
}