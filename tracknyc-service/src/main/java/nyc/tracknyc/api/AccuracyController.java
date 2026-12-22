package nyc.tracknyc.api;

import nyc.tracknyc.accuracy.AccuracyReports;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** How far arrival predictions drift from what the feed finally reported. */
@RestController
@RequestMapping("/api/accuracy")
public class AccuracyController {

    private final AccuracyReports reports;

    public AccuracyController(AccuracyReports reports) {
        this.reports = reports;
    }

    @GetMapping
    public AccuracyReports.Report accuracy() {
        return reports.current();
    }
}
