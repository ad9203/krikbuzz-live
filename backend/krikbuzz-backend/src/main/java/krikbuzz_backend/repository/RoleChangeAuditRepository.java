package krikbuzz_backend.repository;

import krikbuzz_backend.entity.RoleChangeAudit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RoleChangeAuditRepository extends JpaRepository<RoleChangeAudit, Long> {

    List<RoleChangeAudit> findAllByOrderByChangedAtDescIdDesc();
}
