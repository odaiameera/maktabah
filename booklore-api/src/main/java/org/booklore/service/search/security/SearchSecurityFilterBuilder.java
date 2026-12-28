package org.booklore.service.search.security;

import lombok.RequiredArgsConstructor;
import org.booklore.model.dto.BookLoreUser;
import org.booklore.model.dto.ContentRestriction;
import org.booklore.model.dto.Library;
import org.booklore.model.entity.BookEntity;
import org.booklore.model.enums.ContentRestrictionMode;
import org.booklore.model.enums.ContentRestrictionType;
import org.booklore.repository.BookRepository;
import org.booklore.service.restriction.ContentRestrictionService;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Dual-layer security enforcement for Maktabah search:
 * <ol>
 *   <li><b>Query-time Meilisearch filter compilation</b>: Pushes library membership, content
 *       restrictions, and {@code userId} note isolation into Meilisearch so top-K hits and facets
 *       only consider authorized records.</li>
 *   <li><b>Database post-validation</b>: Re-verifies returned {@code bookId}s against live MariaDB
 *       state ({@code deleted != true}, library assignment, and {@link ContentRestrictionService})
 *       so even a momentarily stale search index can never leak revoked or deleted content.</li>
 * </ol>
 */
@Component
@RequiredArgsConstructor
public class SearchSecurityFilterBuilder {

    public static final String DENY_ALL_FILTER = "libraryId = -1";

    private final ContentRestrictionService contentRestrictionService;
    private final BookRepository bookRepository;

    public String buildCatalogOrPassageFilter(BookLoreUser user, Set<Long> requestedLibraryIds, Long scopedBookId, Long scopedFileId) {
        List<String> clauses = new ArrayList<>();

        String libraryClause = buildLibraryClause(user, requestedLibraryIds);
        if (DENY_ALL_FILTER.equals(libraryClause)) {
            return DENY_ALL_FILTER;
        }
        if (libraryClause != null) {
            clauses.add(libraryClause);
        }

        if (scopedBookId != null) {
            clauses.add("bookId = " + scopedBookId);
        }
        if (scopedFileId != null) {
            clauses.add("bookFileId = " + scopedFileId);
        }

        if (!isAdmin(user)) {
            appendRestrictionClauses(user.getId(), clauses);
        }

        return String.join(" AND ", clauses);
    }

    public String buildNotesFilter(BookLoreUser user, Set<Long> requestedLibraryIds, Long scopedBookId) {
        if (user == null || user.getId() == null) {
            return "userId = -1";
        }
        List<String> clauses = new ArrayList<>();
        // Non-negotiable strict note isolation: users only ever query their own notes/highlights
        clauses.add("userId = " + user.getId());

        String base = buildCatalogOrPassageFilter(user, requestedLibraryIds, scopedBookId, null);
        if (DENY_ALL_FILTER.equals(base)) {
            return "userId = -1";
        }
        if (!base.isBlank()) {
            clauses.add("(" + base + ")");
        }
        return String.join(" AND ", clauses);
    }

    /**
     * Live MariaDB post-verification against stale index state.
     * Returns the subset of {@code candidateBookIds} that exist, are not deleted, belong to an
     * accessible library, and pass live {@link ContentRestrictionService} rules.
     */
    public Set<Long> filterAuthorizedBookIdsFromDatabase(Set<Long> candidateBookIds, BookLoreUser user) {
        if (candidateBookIds == null || candidateBookIds.isEmpty() || user == null) {
            return Set.of();
        }
        List<BookEntity> liveBooks = bookRepository.findAllWithMetadataByIds(candidateBookIds).stream()
                .filter(b -> !Boolean.TRUE.equals(b.getDeleted()))
                .collect(Collectors.toList());

        if (!isAdmin(user)) {
            Set<Long> allowedLibs = getAssignedLibraryIds(user);
            liveBooks = liveBooks.stream()
                    .filter(b -> b.getLibrary() != null && allowedLibs.contains(b.getLibrary().getId()))
                    .collect(Collectors.toList());
            liveBooks = contentRestrictionService.applyRestrictions(liveBooks, user.getId());
        }

        return liveBooks.stream().map(BookEntity::getId).collect(Collectors.toSet());
    }

    private String buildLibraryClause(BookLoreUser user, Set<Long> requestedLibraryIds) {
        if (isAdmin(user)) {
            if (requestedLibraryIds != null && !requestedLibraryIds.isEmpty()) {
                return "libraryId IN [" + joinLongs(requestedLibraryIds) + "]";
            }
            return null;
        }
        Set<Long> allowed = getAssignedLibraryIds(user);
        if (requestedLibraryIds != null && !requestedLibraryIds.isEmpty()) {
            allowed = allowed.stream().filter(requestedLibraryIds::contains).collect(Collectors.toSet());
        }
        if (allowed.isEmpty()) {
            return DENY_ALL_FILTER;
        }
        return "libraryId IN [" + joinLongs(allowed) + "]";
    }

    private void appendRestrictionClauses(Long userId, List<String> clauses) {
        if (userId == null) {
            return;
        }
        List<ContentRestriction> restrictions = contentRestrictionService.getUserRestrictions(userId);
        if (restrictions == null || restrictions.isEmpty()) {
            return;
        }

        List<String> excludedCats = extractValues(restrictions, ContentRestrictionType.CATEGORY, ContentRestrictionMode.EXCLUDE);
        List<String> excludedTags = extractValues(restrictions, ContentRestrictionType.TAG, ContentRestrictionMode.EXCLUDE);
        List<String> excludedMoods = extractValues(restrictions, ContentRestrictionType.MOOD, ContentRestrictionMode.EXCLUDE);
        List<String> excludedRatings = extractValues(restrictions, ContentRestrictionType.CONTENT_RATING, ContentRestrictionMode.EXCLUDE);

        List<String> allowedCats = extractValues(restrictions, ContentRestrictionType.CATEGORY, ContentRestrictionMode.ALLOW_ONLY);
        List<String> allowedTags = extractValues(restrictions, ContentRestrictionType.TAG, ContentRestrictionMode.ALLOW_ONLY);
        List<String> allowedMoods = extractValues(restrictions, ContentRestrictionType.MOOD, ContentRestrictionMode.ALLOW_ONLY);
        List<String> allowedRatings = extractValues(restrictions, ContentRestrictionType.CONTENT_RATING, ContentRestrictionMode.ALLOW_ONLY);

        if (!excludedCats.isEmpty()) clauses.add("NOT categoriesLower IN [" + joinStrings(excludedCats) + "]");
        if (!excludedTags.isEmpty()) clauses.add("NOT tagsLower IN [" + joinStrings(excludedTags) + "]");
        if (!excludedMoods.isEmpty()) clauses.add("NOT moodsLower IN [" + joinStrings(excludedMoods) + "]");
        if (!excludedRatings.isEmpty()) clauses.add("NOT contentRatingLower IN [" + joinStrings(excludedRatings) + "]");

        if (!allowedCats.isEmpty()) clauses.add("categoriesLower IN [" + joinStrings(allowedCats) + "]");
        if (!allowedTags.isEmpty()) clauses.add("tagsLower IN [" + joinStrings(allowedTags) + "]");
        if (!allowedMoods.isEmpty()) clauses.add("moodsLower IN [" + joinStrings(allowedMoods) + "]");
        if (!allowedRatings.isEmpty()) clauses.add("contentRatingLower IN [" + joinStrings(allowedRatings) + "]");

        Integer maxAge = restrictions.stream()
                .filter(r -> r.getRestrictionType() == ContentRestrictionType.AGE_RATING
                        && r.getMode() == ContentRestrictionMode.EXCLUDE)
                .map(r -> {
                    try {
                        return Integer.parseInt(r.getValue());
                    } catch (NumberFormatException e) {
                        return null;
                    }
                })
                .filter(Objects::nonNull)
                .min(Integer::compareTo)
                .orElse(null);

        if (maxAge != null) {
            clauses.add("(hasAgeRating = false OR ageRating < " + maxAge + ")");
        }
    }

    private static List<String> extractValues(List<ContentRestriction> list, ContentRestrictionType type, ContentRestrictionMode mode) {
        return list.stream()
                .filter(r -> r.getRestrictionType() == type && r.getMode() == mode && r.getValue() != null)
                .map(r -> r.getValue().trim().toLowerCase())
                .filter(s -> !s.isEmpty())
                .distinct()
                .toList();
    }

    private static boolean isAdmin(BookLoreUser user) {
        return user != null && user.getPermissions() != null && user.getPermissions().isAdmin();
    }

    private static Set<Long> getAssignedLibraryIds(BookLoreUser user) {
        if (user == null || user.getAssignedLibraries() == null) {
            return Set.of();
        }
        return user.getAssignedLibraries().stream()
                .map(Library::getId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    private static String joinLongs(Collection<Long> ids) {
        return ids.stream().map(String::valueOf).collect(Collectors.joining(", "));
    }

    public static String escapeFilterLiteral(String value) {
        if (value == null) {
            return "\"\"";
        }
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + escaped + "\"";
    }

    private static String joinStrings(Collection<String> values) {
        return values.stream().map(SearchSecurityFilterBuilder::escapeFilterLiteral).collect(Collectors.joining(", "));
    }
}
