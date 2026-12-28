package com.reactor.glowroot.agent.runtime;

/** Bounded open-addressed snapshot lookup with lazy table growth and identity fast-path. */
public final class OperationRegistry {
    private final OperationTelemetrySink sink;
    private final String type;
    private final int capacity;
    private final int maxTableSize;
    private volatile OperationTable table;

    public OperationRegistry(OperationTelemetrySink sink, String type, int capacity) {
        if (capacity < 1 || capacity > 64) throw new IllegalArgumentException("capacity must be 1..64");
        this.sink = sink;
        this.type = type;
        this.capacity = capacity;
        int maxCap = 2;
        while (maxCap < capacity * 2) maxCap <<= 1;
        this.maxTableSize = maxCap;
        int initialCap = Math.min(16, maxCap);
        this.table = new OperationTable(
                new String[initialCap],
                new String[initialCap],
                new NativeOperation[initialCap],
                0);
    }

    public NativeOperation operation(String service, String method) {
        if (sink == null || service == null || method == null) return NativeOperation.NOOP;
        OperationTable snapshot = table;
        NativeOperation found = find(snapshot, service, method);
        if (found != null) return found;
        return snapshot.size >= capacity ? NativeOperation.NOOP : register(service, method);
    }

    private static NativeOperation find(OperationTable snapshot, String service, String method) {
        int mask = snapshot.mask;
        int index = spreadHash(service, method) & mask;
        String entryService;
        while ((entryService = snapshot.services[index]) != null) {
            String entryMethod = snapshot.methods[index];
            if ((entryService == service && entryMethod == method)
                    || (entryService.equals(service) && entryMethod.equals(method))) {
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

        StringBuilder opName = new StringBuilder(service.length() + 1 + method.length());
        opName.append(service).append('#').append(method);
        NativeOperation operation = NativeOperation.register(sink, type, opName.toString());
        int nextSize = snapshot.size + 1;
        String[] nextServices;
        String[] nextMethods;
        NativeOperation[] nextOps;
        int nextMask;
        if (nextSize * 2 > snapshot.services.length && snapshot.services.length < maxTableSize) {
            int newCap = Math.min(snapshot.services.length << 1, maxTableSize);
            nextMask = newCap - 1;
            nextServices = new String[newCap];
            nextMethods = new String[newCap];
            nextOps = new NativeOperation[newCap];
            for (int i = 0; i < snapshot.services.length; i++) {
                String existingService = snapshot.services[i];
                if (existingService != null) {
                    String existingMethod = snapshot.methods[i];
                    int idx = spreadHash(existingService, existingMethod) & nextMask;
                    while (nextServices[idx] != null) idx = (idx + 1) & nextMask;
                    nextServices[idx] = existingService;
                    nextMethods[idx] = existingMethod;
                    nextOps[idx] = snapshot.operations[i];
                }
            }
        } else {
            nextMask = snapshot.mask;
            nextServices = snapshot.services.clone();
            nextMethods = snapshot.methods.clone();
            nextOps = snapshot.operations.clone();
        }
        int index = spreadHash(service, method) & nextMask;
        while (nextServices[index] != null) {
            index = (index + 1) & nextMask;
        }
        nextServices[index] = service;
        nextMethods[index] = method;
        nextOps[index] = operation;
        table = new OperationTable(nextServices, nextMethods, nextOps, nextSize);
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
        final int mask;

        OperationTable(String[] services, String[] methods, NativeOperation[] operations, int size) {
            this.services = services;
            this.methods = methods;
            this.operations = operations;
            this.size = size;
            this.mask = services.length - 1;
        }
    }
}
