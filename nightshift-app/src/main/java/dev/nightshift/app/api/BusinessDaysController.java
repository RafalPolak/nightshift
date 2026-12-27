package dev.nightshift.app.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.nightshift.app.ops.BusinessDayQueries;
import dev.nightshift.app.ops.BusinessDayQueries.Day;
import dev.nightshift.app.ops.BusinessDayQueries.DiscrepancyRow;
import dev.nightshift.app.ops.BusinessDayQueries.Page;
import dev.nightshift.app.ops.BusinessDayQueries.Reject;
import dev.nightshift.app.ops.BusinessDayQueries.StoreDay;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only: how far the business days have come, and what was found on them. */
@Tag(name = "Business days", description = "How far a day has come and what was found")
@RestController
@RequestMapping("/api/v1/business-days")
class BusinessDaysController {

    /** The fields of the day and its stores in one flat object. */
    record DayDetails(@JsonUnwrapped Day day, List<StoreDay> stores) {}

    private final BusinessDayQueries days;

    BusinessDaysController(BusinessDayQueries days) {
        this.days = days;
    }

    @Operation(summary = "List the latest business days")
    @GetMapping
    List<Day> list(@RequestParam(defaultValue = "30") @Min(1) @Max(400) int limit) {
        return days.findLatest(limit);
    }

    @Operation(summary = "Show a business day with its stores")
    @GetMapping("/{date}")
    DayDetails get(@PathVariable LocalDate date) {
        return new DayDetails(days.get(date), days.findStores(date));
    }

    @Operation(summary = "List the discrepancies of a business day")
    @GetMapping("/{date}/discrepancies")
    Page<DiscrepancyRow> discrepancies(
            @PathVariable LocalDate date,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(500) int size) {
        return days.findDiscrepancies(date, page, size);
    }

    @Operation(summary = "List the records of a business day that were rejected")
    @GetMapping("/{date}/rejects")
    Page<Reject> rejects(
            @PathVariable LocalDate date,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(500) int size) {
        return days.findRejects(date, page, size);
    }
}
