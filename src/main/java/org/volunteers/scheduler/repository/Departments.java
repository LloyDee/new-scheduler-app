package org.volunteers.scheduler.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.volunteers.scheduler.model.Department;

public interface Departments extends JpaRepository<Department, Long> {
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "event")
    List<Department> findByEventIdOrderByNameAscIdAsc(Long eventId);
    org.springframework.data.domain.Page<Department> findByEventIdOrderByNameAscIdAsc(Long eventId, org.springframework.data.domain.Pageable pageable);
    long countByEventId(long eventId);
}
