package com.reactor.glowroot.agent.runtime;

/** Bounded open-addressed snapshot lookup: zero composite-key or nested-map overhead on hot calls. */
public final class OperationRegistry {
    private final OperationTelemetrySink sink;
    private final String type;
    private final int capacity;
    private final int mask;
    private volatile OperationTable table;

    public OperationRegistry(OperationTelemetrySink sink, String type, int capacity) {
        if (capacity < 1 || capacity > 64) throw new IllegalArgumentException("capacity must be 1..64");
        this.sink = sink;
        this.type = type;
        this.capacity = capacity;
        int tableSize = 2;
        while (tableSize < capacity * 2) tableSize <<= 1;
        this.mask = tableSize - 1;
        this.table = new OperationTable(new String[tableSize], new String[tableSize], new NativeOperation[tableSize], 0);
    }

    public NativeOperation operation(String service, String method) {
        if (sink == null || service == null || method == null) return NativeOperation.NOOP;
        OperationTable snapshot = table;
        NativeOperation found = find(snapshot, service, method);
        if (found != null) return found;
        return snapshot.size >= capacity ? NativeOperation.NOOP : register(service, method);
    }

    private NativeOperation find(OperationTable snapshot, String service, String method) {
        int index = spreadHash(service, method) & mask;
        String entryService;
        while ((entryService = snapshot.services[index]) != null) {
            if (entryService.equals(service) && snapshot.methods[index].equals(method)) {
                return snapshot.operations[index];
            }
            index = (index + 1) & mask;
        }
        return null;
    }

    private synchronized NativeOperation register(String service, String method) {
        OperationTable snapshot = table;
        NativeOperation found = find(snapshot, service, method);
        if (found != null) return found;
        if (snapshot.size >= capacity || service.length() + method.length() > 254) return NativeOperation.NOOP;

        int index = spreadHash(service, method) & mask;
        while (snapshot.services[index] != null) {
            index = (index + 1) & mask;
        }
        NativeOperation operation = NativeOperation.register(sink, type, service + "#" + method);
        String[] nextServices = snapshot.services.clone();
        String[] nextMethods = snapshot.methods.clone();
        NativeOperation[] nextOps = snapshot.operations.clone();
        nextServices[index] = service;
        nextMethods[index] = method;
        nextOps[index] = operation;
        table = new OperationTable(nextServices, nextMethods, nextOps, snapshot.size + 1);
        return operation;
    }

    private static int spreadHash(String service, String method) {
        int hash = 31 * service.hashCode() + method.hashCode();
        return hash ^ (hash >>> 16);
    }

    private static final class OperationTable {
        final String[] services;
        final String[] methods;
        final NativeOperation[] operations;
        final int size;

        OperationTable(String[] services, String[] methods, NativeOperation[] operations, int size) {
            this.services = services;
            this.methods = methods;
            this.operations = operations;
            this.size = size;
        }
    }
}
