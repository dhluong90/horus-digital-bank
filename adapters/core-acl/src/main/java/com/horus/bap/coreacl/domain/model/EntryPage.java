package com.horus.bap.coreacl.domain.model;

import java.time.LocalDate;
import java.util.List;

/** A page of entries, newest first. {@code earliestAvailableDate} is null when the core sets no limit. */
public record EntryPage(List<CoreEntry> data, boolean hasNext, LocalDate earliestAvailableDate) {
}
