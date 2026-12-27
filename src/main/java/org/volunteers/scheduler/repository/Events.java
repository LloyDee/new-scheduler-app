package org.volunteers.scheduler.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.volunteers.scheduler.model.Event;

public interface Events extends JpaRepository<Event, Long> {
    @org.springframework.data.jpa.repository.Query("""
        select e from Event e
        order by case when e.id = :active then 0 else 1 end, e.startDate desc, e.id desc
        """)
    List<Event> switcher(long active, org.springframework.data.domain.Pageable limit);

    interface HomeCounts {
        long getVolunteers();
        long getDepartments();
        long getShifts();
        long getMissing();
    }

    @org.springframework.data.jpa.repository.Query("""
        select (select count(v) from Volunteer v where v.event.id = :id and v.participationEnded = false) as volunteers,
               (select count(d) from Department d where d.event.id = :id) as departments,
               count(s) as shifts,
               coalesce(sum(case when s.requiredCount > (select count(a) from Assignment a where a.shift = s)
                   then s.requiredCount - (select count(a) from Assignment a where a.shift = s) else 0 end), 0) as missing
        from Shift s where s.department.event.id = :id
        """)
    HomeCounts homeCounts(long id);
    List<Event> findAllByOrderByStartDateDescIdDesc();
    org.springframework.data.domain.Page<Event> findAllByOrderByStartDateDescIdDesc(org.springframework.data.domain.Pageable pageable);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select e from Event e where e.id = :id")
    java.util.Optional<Event> lockForVolunteerUpdate(@org.springframework.data.repository.query.Param("id") long id);
}
