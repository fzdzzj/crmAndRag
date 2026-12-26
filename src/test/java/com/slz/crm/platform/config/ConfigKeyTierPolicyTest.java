package com.slz.crm.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.slz.crm.knowledge.retrieval.KbRetrievalStrategyWhitelist;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 动态配置键三档定级封闭表 census 防呆测试。
 *
 * <p>三重锁：① 注册表全集与三档封闭集构成完全分区（68 键无遗漏、无跨档重复）；② {@code tierOf} 判定与所在封闭集一致， 三档计数为 OPERATIONAL 36 /
 * COST 27 / STRUCTURAL 5；③ per-KB 白名单 12 键全集 ⊆ OPERATIONAL 档。
 *
 * <p>注册表新增键未登记定级时默认落 OPERATIONAL，本 census 会先行报错提醒同步登记定级表并更新 {@code docs/dynamic-config-keys.md}。
 */
class ConfigKeyTierPolicyTest {

  private static final DynamicConfigKeyRegistry REGISTRY =
      new DynamicConfigKeyRegistry(new ObjectMapper());

  @Test
  @DisplayName("census：注册表 68 键与三档封闭集完全分区，计数恰 36/27/5")
  void registryPartitionsExactlyIntoTiers() {
    Collection<ConfigKeyDefinition> defs = REGISTRY.definitions();
    assertThat(defs).hasSize(68);

    Set<String> all = new LinkedHashSet<>();
    all.addAll(ConfigKeyTierPolicy.operationalKeys());
    all.addAll(ConfigKeyTierPolicy.costKeys());
    all.addAll(ConfigKeyTierPolicy.structuralKeys());
    assertThat(ConfigKeyTierPolicy.operationalKeys()).hasSize(36);
    assertThat(ConfigKeyTierPolicy.costKeys()).hasSize(27);
    assertThat(ConfigKeyTierPolicy.structuralKeys()).hasSize(5);
    assertThat(all).hasSize(68);

    Set<String> registryKeys = new LinkedHashSet<>();
    for (ConfigKeyDefinition def : defs) {
      registryKeys.add(def.key());
      switch (ConfigKeyTierPolicy.tierOf(def)) {
        case OPERATIONAL -> assertThat(ConfigKeyTierPolicy.operationalKeys()).contains(def.key());
        case COST -> assertThat(ConfigKeyTierPolicy.costKeys()).contains(def.key());
        case STRUCTURAL -> assertThat(ConfigKeyTierPolicy.structuralKeys()).contains(def.key());
      }
    }
    assertThat(registryKeys).containsExactlyInAnyOrderElementsOf(all);
  }

  @Test
  @DisplayName("census：P-ac per-KB 12 键白名单全集落 OPERATIONAL 档")
  void perKbWhitelistAllOperational() {
    assertThat(ConfigKeyTierPolicy.operationalKeys())
        .containsAll(KbRetrievalStrategyWhitelist.KEYS);
  }
}
