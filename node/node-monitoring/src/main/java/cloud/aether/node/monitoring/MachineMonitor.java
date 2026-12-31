package cloud.aether.node.monitoring;

import cloud.aether.api.model.HardwareInfo;
import cloud.aether.api.model.ResourceUsage;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.NetworkIF;
import oshi.software.os.OSProcess;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Measures the machine and the managed processes. Rates cover the time since the previous call. */
public final class MachineMonitor {
    private static final long MB = 1024 * 1024;

    /**
     * @param cpuPercent 100 equals one full core
     */
    public record ProcessUsage(double cpuPercent, long memoryMb, long uptimeSeconds) {
    }

    private final SystemInfo system = new SystemInfo();
    private final CentralProcessor processor = system.getHardware().getProcessor();
    private final Path dataDirectory;
    private final Map<Long, OSProcess> previous = new HashMap<>();
    private long[] ticks = processor.getSystemCpuLoadTicks();
    private long networkAt;
    private long received;
    private long sent;

    /** @param dataDirectory disk space is measured on the file system of this directory */
    public MachineMonitor(Path dataDirectory) {
        this.dataDirectory = dataDirectory;
        network();
    }

    public HardwareInfo hardware() {
        var os = system.getOperatingSystem();
        return new HardwareInfo(os.getFamily() + " " + os.getVersionInfo().getVersion(), System.getProperty("os.arch"),
            processor.getProcessorIdentifier().getName().strip(), processor.getLogicalProcessorCount(), system.getHardware().getMemory().getTotal() / MB,
            disk()[1], System.getProperty("java.version"));
    }

    public synchronized ResourceUsage usage() {
        double cpu = Math.clamp(processor.getSystemCpuLoadBetweenTicks(ticks) * 100, 0, 100);
        ticks = processor.getSystemCpuLoadTicks();
        var memory = system.getHardware().getMemory();
        var disk = disk();
        var rates = network();
        return new ResourceUsage(round(cpu), round(Math.max(0, processor.getSystemLoadAverage(1)[0])), (memory.getTotal() - memory.getAvailable()) / MB,
            memory.getTotal() / MB, disk[0], disk[1], rates[0], rates[1], system.getOperatingSystem().getSystemUptime());
    }

    public synchronized Optional<ProcessUsage> process(long pid) {
        var current = system.getOperatingSystem().getProcess((int) pid);
        if (current == null) {
            previous.remove(pid);
            return Optional.empty();
        }
        var before = previous.put(pid, current);
        double load = before == null ? current.getProcessCpuLoadCumulative() : current.getProcessCpuLoadBetweenTicks(before);
        return Optional.of(new ProcessUsage(round(Math.max(0, load * 100)), current.getResidentMemory() / MB, current.getUpTime() / 1000));
    }

    public synchronized void forget(long pid) {
        previous.remove(pid);
    }

    /** Used and total MiB. */
    private long[] disk() {
        try {
            var store = Files.getFileStore(dataDirectory);
            return new long[] {(store.getTotalSpace() - store.getUsableSpace()) / MB, store.getTotalSpace() / MB};
        } catch (IOException e) {
            return new long[] {0, 0};
        }
    }

    private long[] network() {
        long totalReceived = 0;
        long totalSent = 0;
        List<NetworkIF> interfaces = system.getHardware().getNetworkIFs(false);
        for (var network : interfaces) {
            totalReceived += network.getBytesRecv();
            totalSent += network.getBytesSent();
        }
        long now = System.nanoTime();
        double seconds = networkAt == 0 ? 0 : (now - networkAt) / 1e9;
        var rates = seconds <= 0 ? new long[] {0, 0}
            : new long[] {(long) Math.max(0, (totalReceived - received) / seconds), (long) Math.max(0, (totalSent - sent) / seconds)};
        networkAt = now;
        received = totalReceived;
        sent = totalSent;
        return rates;
    }

    private static double round(double value) {
        return Math.round(value * 10) / 10.0;
    }
}
