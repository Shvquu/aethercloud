package cloud.aether.api.model;

/** A problem detected by the diagnostics run, with a suggested next step. */
public record Finding(AlertView.Severity severity, String category, String subject, String message, String remedy) {
}
