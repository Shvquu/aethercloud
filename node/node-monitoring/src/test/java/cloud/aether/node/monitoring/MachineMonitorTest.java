package cloud.aether.node.monitoring;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class MachineMonitorTest {
    @Test
    void measuresThisMachineAndProcess() throws Exception {
        var monitor = new MachineMonitor(Path.of("."));
        var hardware = monitor.hardware();
        assertThat(hardware.cpuCores()).isPositive();
        assertThat(hardware.memoryMb()).isGreaterThan(256);
        assertThat(hardware.diskMb()).isPositive();
        Thread.sleep(300);
        var usage = monitor.usage();
        assertThat(usage.cpuPercent()).isBetween(0.0, 100.0);
        assertThat(usage.memoryUsedMb()).isBetween(1L, usage.memoryTotalMb());
        long pid = ProcessHandle.current().pid();
        monitor.process(pid);
        long end = System.nanoTime() + 500_000_000L;
        double x = 0;
        while (System.nanoTime() < end) {
            x += Math.sqrt(x + 1);
        }
        var process = monitor.process(pid).orElseThrow();
        assertThat(process.cpuPercent()).as("busy loop %s", x).isGreaterThan(20);
        assertThat(process.memoryMb()).isPositive();
        assertThat(monitor.process(Integer.MAX_VALUE - 7L)).isEmpty();
    }
}
