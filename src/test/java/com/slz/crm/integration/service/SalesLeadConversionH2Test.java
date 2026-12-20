package com.slz.crm.integration.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.slz.crm.common.untils.BaseUnit;
import com.slz.crm.pojo.ao.RoleAO;
import com.slz.crm.pojo.dto.LeadConvertDTO;
import com.slz.crm.pojo.vo.LeadConvertVO;
import com.slz.crm.server.service.SalesLeadService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;

/** 在离线 H2 上验证真实 mapper 与 Spring 事务的转化并发及回滚。 */
@SpringBootTest(
    properties = {
      "spring.flyway.enabled=false",
      "auto-table.mode=none",
      "rag.reingest.trigger=",
      "rag.reingest.operator-id=",
      "spring.datasource.url=jdbc:h2:mem:sales-lead-test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000"
    })
@ActiveProfiles("test")
@Sql(
    scripts = "/sales-lead-conversion-h2.sql",
    executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
class SalesLeadConversionH2Test {

  @Autowired private SalesLeadService salesLeadService;
  @Autowired private JdbcTemplate jdbcTemplate;

  @MockitoSpyBean(name = "embeddingTaskExecutor")
  private ThreadPoolTaskExecutor embeddingTaskExecutor;

  @BeforeEach
  void interceptVectorDispatch() {
    doNothing().when(embeddingTaskExecutor).execute(any(Runnable.class));
  }

  @Test
  void concurrentConversionReturnsOneCommittedSetOfIds() throws Exception {
    long leadId = 100L;
    addLead(leadId, "Concurrent Lead", "Concurrent Company", "13900000111");
    LeadConvertDTO request = conversion(leadId, "Concurrent Opportunity");
    CountDownLatch start = new CountDownLatch(1);

    LeadConvertVO result;
    try (var workers = Executors.newFixedThreadPool(2)) {
      Future<LeadConvertVO> left = workers.submit(() -> convertAfter(start, request));
      Future<LeadConvertVO> right = workers.submit(() -> convertAfter(start, request));
      start.countDown();
      result = left.get(10, TimeUnit.SECONDS);
      assertEquals(result, right.get(10, TimeUnit.SECONDS));
    }

    assertNotNull(result.getCompanyId());
    assertNotNull(result.getContactId());
    assertNotNull(result.getOpportunityId());
    assertEquals(
        1,
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM customer_company WHERE company_name = ?",
            Integer.class,
            "Concurrent Company"));
    assertEquals(
        1,
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM customer_contact WHERE company_id = ?",
            Integer.class,
            result.getCompanyId()));
    assertEquals(
        1,
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM sales_opportunity WHERE company_id = ?",
            Integer.class,
            result.getCompanyId()));
    verify(embeddingTaskExecutor).execute(any(Runnable.class));
  }

  @Test
  void contactFailureRollsBackCompanyAndKeepsLeadUnconverted() {
    long leadId = 101L;
    addLead(leadId, "Rollback Lead", "Rollback Company", null);
    LeadConvertDTO request = conversion(leadId, "Rollback Opportunity");

    authenticate();
    try {
      assertThrows(DataIntegrityViolationException.class, () -> salesLeadService.convert(request));
    } finally {
      BaseUnit.removeCurrentId();
    }

    assertEquals(
        0,
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM customer_company WHERE company_name = ?",
            Integer.class,
            "Rollback Company"));
    assertEquals(
        0,
        jdbcTemplate.queryForObject(
            "SELECT status FROM sales_lead WHERE id = ?", Integer.class, leadId));
    assertNull(
        jdbcTemplate.queryForObject(
            "SELECT converted_company_id FROM sales_lead WHERE id = ?", Long.class, leadId));
    verify(embeddingTaskExecutor, never()).execute(any(Runnable.class));
  }

  private LeadConvertVO convertAfter(CountDownLatch start, LeadConvertDTO request)
      throws InterruptedException {
    start.await();
    authenticate();
    try {
      return salesLeadService.convert(request);
    } finally {
      BaseUnit.removeCurrentId();
    }
  }

  private void addLead(long id, String name, String company, String phone) {
    jdbcTemplate.update(
        "INSERT INTO sales_lead (id, name, company_name, phone, owner_id, creator_id)"
            + " VALUES (?, ?, ?, ?, 1, 1)",
        id,
        name,
        company,
        phone);
  }

  private static LeadConvertDTO conversion(Long leadId, String opportunityName) {
    LeadConvertDTO dto = new LeadConvertDTO();
    dto.setLeadId(leadId);
    dto.setCreateOpportunity(true);
    dto.setOpportunityName(opportunityName);
    return dto;
  }

  private static void authenticate() {
    RoleAO role = new RoleAO();
    role.setId(1L);
    role.setRoleId(1L);
    BaseUnit.setCurrentRole(role);
  }
}
