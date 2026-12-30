package zas.admin.zec.backend.actions.analyze;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.BulkStatusUpdateRequest;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.MessageFeedback;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.NewCounts;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.SourceFeedback;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.Stats;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.StatusUpdateRequest;
import zas.admin.zec.backend.actions.analyze.model.FeedbackReportConfig;
import zas.admin.zec.backend.config.security.RequireAdmin;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;

import java.util.List;

@RequireAdmin
@RestController
@RequestMapping("/api/feedback")
public class FeedbackKPIController {

    private final FeedbackQueryService svc;
    private final FeedbackReportConfigService reportConfigService;

    public FeedbackKPIController(FeedbackQueryService svc, FeedbackReportConfigService reportConfigService) {
        this.svc = svc;
        this.reportConfigService = reportConfigService;
    }

    @GetMapping("/stats")
    public Stats stats(@RequestParam(value = "range", required = false) String range,
                       @RequestParam(value = "type", defaultValue = "ANSWER") FeedbackType type) {
        return svc.stats(range, type);
    }

    @GetMapping("/messages")
    public List<MessageFeedback> listMessages(@RequestParam(value = "range", required = false) String range,
                                              @RequestParam(value = "includeDetails", defaultValue = "false") boolean includeDetails,
                                              @RequestParam(value = "status", required = false) FeedbackStatus status,
                                              @RequestParam(value = "category", required = false) FeedbackCategory category,
                                              @RequestParam(value = "type", defaultValue = "ANSWER") FeedbackType type) {

        return svc.listMessages(range, includeDetails, status, category, type);
    }

    @GetMapping("/sources")
    public List<SourceFeedback> listSources(@RequestParam(value = "range", required = false) String range,
                                             @RequestParam(value = "status", required = false) FeedbackStatus status,
                                             @RequestParam(value = "category", required = false) FeedbackCategory category) {
        return svc.listSources(range, status, category);
    }

    @PatchMapping("/messages/{id}/status")
    public MessageFeedback updateMessageStatus(@PathVariable Long id, @RequestBody StatusUpdateRequest request) {
        return svc.updateMessageFeedbackStatus(id, request.status());
    }

    @PatchMapping("/sources/{id}/status")
    public SourceFeedback updateSourceStatus(@PathVariable Long id, @RequestBody StatusUpdateRequest request) {
        return svc.updateSourceFeedbackStatus(id, request.status());
    }

    @PatchMapping("/messages/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateMessageStatuses(@Valid @RequestBody BulkStatusUpdateRequest request) {
        svc.updateMessageFeedbackStatuses(request.ids(), request.status());
    }

    @PatchMapping("/sources/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateSourceStatuses(@Valid @RequestBody BulkStatusUpdateRequest request) {
        svc.updateSourceFeedbackStatuses(request.ids(), request.status());
    }

    @GetMapping("/new-count")
    public NewCounts newCount() {
        return svc.newCounts();
    }

    @GetMapping("/report-config")
    public FeedbackReportConfig getReportConfig() {
        return reportConfigService.get();
    }

    @PutMapping("/report-config")
    public FeedbackReportConfig updateReportConfig(@Valid @RequestBody FeedbackReportConfig config) {
        return reportConfigService.update(config);
    }
}


