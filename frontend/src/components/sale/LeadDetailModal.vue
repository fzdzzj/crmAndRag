<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import {
  Button,
  Descriptions,
  DescriptionsItem,
  Modal,
  Spin,
  Tag,
} from 'ant-design-vue';
import Permission from '@/components/common/Permission.vue';
import { useQuerySalesLeadDetail } from '@/hooks/useSalesLead';

interface SalesLeadDetailRecord {
  id?: number;
  name?: string;
  companyName?: string;
  phone?: string;
  email?: string;
  source?: string;
  status?: number;
  ownerId?: number;
  ownerName?: string;
  convertedCompanyId?: number | null;
  convertedContactId?: number | null;
  convertedOpportunityId?: number | null;
  convertedTime?: string;
  remark?: string;
  createTime?: string;
  updateTime?: string;
}

const statusLabels: Readonly<Record<number, { text: string; color: string }>> = {
  0: { text: '待跟进', color: 'blue' },
  1: { text: '跟进中', color: 'gold' },
  2: { text: '已转化', color: 'green' },
  3: { text: '已关闭无效', color: 'default' },
};

const router = useRouter();
const leadId = ref<number | undefined>(undefined);
const innerOpen = ref(false);
const { data: detail, isLoading, refetch } = useQuerySalesLeadDetail(leadId);

const lead = computed<SalesLeadDetailRecord | undefined>(() => detail.value);
const statusMeta = computed(() => {
  const status = lead.value?.status;
  return status == null ? { text: '-', color: 'default' } : statusLabels[status] ?? { text: '未知', color: 'default' };
});
const companyId = computed(() => lead.value?.convertedCompanyId ?? null);
const contactId = computed(() => lead.value?.convertedContactId ?? null);
const opportunityId = computed(() => lead.value?.convertedOpportunityId ?? null);
const showAssociations = computed(
  () =>
    lead.value?.status === 2 ||
    companyId.value != null ||
    contactId.value != null ||
    opportunityId.value != null,
);

watch(
  () => [innerOpen.value, leadId.value] as const,
  ([open, id]) => {
    if (open && id) {
      void refetch();
    }
  },
);

function open(record: SalesLeadDetailRecord) {
  leadId.value = record.id;
  innerOpen.value = true;
}

function close() {
  innerOpen.value = false;
}

function openCompany() {
  if (companyId.value == null) return;
  void router.push({
    path: '/client/list',
    query: { 'filters.id': String(companyId.value) },
  });
}

function openContact() {
  if (contactId.value == null) return;
  void router.push({
    path: '/client/contacts',
    query: { 'filters.id': String(contactId.value) },
  });
}

defineExpose({ open, close });
</script>

<template>
  <Modal
    v-model:open="innerOpen"
    title="查看线索详情"
    :footer="null"
    width="720px"
  >
    <div class="lead-detail-content">
      <Spin :spinning="isLoading" tip="Loading...">
        <Descriptions v-if="lead" bordered :column="1" size="small">
          <DescriptionsItem label="线索ID">
            {{ lead.id ?? '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="联系人姓名">
            {{ lead.name || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="公司名称">
            {{ lead.companyName || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="手机">
            {{ lead.phone || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="邮箱">
            {{ lead.email || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="线索来源">
            {{ lead.source || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="线索状态">
            <Tag :color="statusMeta.color">{{ statusMeta.text }}</Tag>
          </DescriptionsItem>
          <DescriptionsItem label="负责人">
            {{ lead.ownerName || (lead.ownerId != null ? `#${lead.ownerId}` : '-') }}
          </DescriptionsItem>
          <DescriptionsItem label="备注">
            {{ lead.remark || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="创建时间">
            {{ lead.createTime || '-' }}
          </DescriptionsItem>
          <DescriptionsItem label="更新时间">
            {{ lead.updateTime || '-' }}
          </DescriptionsItem>
          <template v-if="showAssociations">
            <DescriptionsItem label="转化时间">
              {{ lead.convertedTime || '-' }}
            </DescriptionsItem>
            <DescriptionsItem label="关联客户">
              <template v-if="companyId != null">
                <span class="lead-company-association">
                  关联客户 #{{ companyId }}<template v-if="lead.companyName">（{{ lead.companyName }}）</template>
                </span>
                <Permission :endpoint="'GET /company/custom'">
                  <Button
                    type="link"
                    size="small"
                    class="lead-company-link"
                    @click="openCompany"
                  >
                    查看客户
                  </Button>
                </Permission>
              </template>
              <span v-else class="lead-company-empty text-gray-400">暂无关联客户</span>
            </DescriptionsItem>
            <DescriptionsItem label="关联联系人">
              <template v-if="contactId != null">
                <span class="lead-contact-association">
                  关联联系人 #{{ contactId }}<template v-if="lead.name">（{{ lead.name }}）</template>
                </span>
                <Permission :endpoint="'GET /contact/search'">
                  <Button
                    type="link"
                    size="small"
                    class="lead-contact-link"
                    @click="openContact"
                  >
                    查看联系人
                  </Button>
                </Permission>
              </template>
              <span v-else class="lead-contact-empty text-gray-400">暂无关联联系人</span>
            </DescriptionsItem>
            <DescriptionsItem label="关联商机">
              <span v-if="opportunityId != null" class="lead-opportunity-association">
                关联商机 #{{ opportunityId }}
              </span>
              <span v-else class="lead-opportunity-empty text-gray-400">未创建商机</span>
            </DescriptionsItem>
          </template>
        </Descriptions>
      </Spin>
    </div>
  </Modal>
</template>
