package cc.ivera.bill.domain.gateway;

import cc.ivera.bill.domain.model.BillReconcileSummary;

/**
 * 对账差异告警网关端口：当批次不平账或存在 OPEN 差异时触发运维/财务告警。
 */
public interface ReconcileAlertGateway {

    void notifyUnbalanced(BillReconcileSummary summary);
}
