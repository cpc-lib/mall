package cc.ivera.bill.interfaces;

import cc.ivera.bill.application.BillReconcileService;
import cc.ivera.bill.application.MultiChannelAutoReconcileService;
import cc.ivera.bill.domain.model.BillImport;
import cc.ivera.bill.domain.model.BillReconcileDiscrepancy;
import cc.ivera.bill.domain.model.BillRecord;
import cc.ivera.bill.application.dto.PullChannelBillRequest;
import cc.ivera.bill.application.dto.ResolveDiscrepancyRequest;
import cc.ivera.bill.application.vo.BillDiscrepancyVO;
import cc.ivera.bill.application.vo.BillImportVO;
import cc.ivera.bill.application.vo.BillReconcileDrilldownVO;
import cc.ivera.bill.application.vo.BillReconcileSummaryVO;
import cc.ivera.bill.application.vo.BillRecordVO;
import cc.ivera.shared.web.PageVO;
import cc.ivera.shared.web.R;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import jakarta.validation.Valid;
import java.util.List;

/**
 * 微信交易账单账账核对接口（管理员）。
 * 基路径 /api/reconciliation 由 AuthInterceptor 做登录 + ROLE_ADMIN 鉴权。
 *
 * <p>流程：上传微信交易账单文件（ALL/SUCCESS/REFUND）→ 渠道流水入库 →
 * 与平台 t_payment_order/t_refund_order 双向逐笔核对 → 汇总平衡 → 差异单查询与人工处理。
 */
@RestController
@RequestMapping("/api/reconciliation")
@CrossOrigin
public class ReconciliationController {

    private final BillReconcileService billReconcileService;
    private final MultiChannelAutoReconcileService autoReconcileService;

    public ReconciliationController(BillReconcileService billReconcileService, MultiChannelAutoReconcileService autoReconcileService) {
        this.billReconcileService = billReconcileService;
        this.autoReconcileService = autoReconcileService;
    }

    @PostMapping("/bill/auto-run")
    public R<List<java.util.Map<String, Object>>> autoRunAllChannels(
        @RequestParam(value = "billDate", required = false) String billDate) {
        List<java.util.Map<String, Object>> outcomes = autoReconcileService.runForDate(billDate);
        return R.ok(outcomes).setMessage("多渠道自动对账执行完成");
    }

    /**
     * 上传微信交易账单文件并自动对账。
     * 同文件重复上传幂等返回原批次；同账单日重复上传被拒绝。
     */
    @PostMapping("/bill/pull")
    public R<BillImportVO> pullChannelBill(@RequestBody @Valid PullChannelBillRequest request) {
        BillImport billImport = billReconcileService.pullAndReconcile(
            request.getChannelCode(), request.getBillDate());
        return R.ok(BillImportVO.from(billImport)).setMessage("渠道账单拉取并对账完成");
    }

    @GetMapping("/channels")
    public R<List<java.util.Map<String, String>>> supportedChannels() {
        return R.ok(List.of(
            java.util.Map.of("code", "STRIPE", "name", "Stripe"),
            java.util.Map.of("code", "APPLE_PAY", "name", "Apple Pay (Stripe)"),
            java.util.Map.of("code", "GOOGLE_PAY", "name", "Google Pay (Stripe)"),
            java.util.Map.of("code", "PAYPAL", "name", "PayPal"),
            java.util.Map.of("code", "ALIPAY", "name", "支付宝"),
            java.util.Map.of("code", "WXPAY", "name", "微信支付")
        ));
    }

    @PostMapping("/bill/upload")
    public R<BillImportVO> uploadBill(
        @RequestParam("file") MultipartFile file,
        @RequestParam("billDate") String billDate,
        @RequestParam(value = "billType", required = false) String billType) {
        BillImport billImport = billReconcileService.uploadBill(file, billDate, billType);
        return R.ok(BillImportVO.from(billImport));
    }

    /**
     * 对已导入批次重新触发对账；已对账批次幂等返回现有结果。
     */
    @PostMapping("/imports/{importNo}/reconcile")
    public R<BillImportVO> reconcile(@PathVariable String importNo) {
        BillImport billImport = billReconcileService.reconcileByImportNo(importNo);
        return R.ok(BillImportVO.from(billImport));
    }

    /**
     * 导入批次分页（按 id 倒序），billDate 非空时按账单日期过滤。
     */
    @GetMapping("/imports")
    public R<PageVO<BillImportVO>> listImports(
        @RequestParam(value = "billDate", required = false) String billDate,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "10") int size) {
        PageVO<BillImport> result = billReconcileService.listImports(billDate, page, size);
        PageVO<BillImportVO> vo = new PageVO<>();
        vo.setTotal(result.getTotal());
        vo.setPage(result.getPage());
        vo.setSize(result.getSize());
        vo.setRecords(BillImportVO.from(result.getRecords()));
        return R.ok(vo);
    }

    /**
     * 导入批次详情。
     */
    @GetMapping("/imports/{importNo}")
    public R<BillImportVO> getImport(@PathVariable String importNo) {
        return R.ok(BillImportVO.from(billReconcileService.getByImportNo(importNo)));
    }

    /**
     * 账账核对汇总：渠道账 vs 平台账的支付/退款笔数、金额、净额和平账状态。
     */
    @GetMapping("/imports/{importNo}/summary")
    public R<BillReconcileSummaryVO> summary(@PathVariable String importNo) {
        return R.ok(BillReconcileSummaryVO.from(billReconcileService.getSummary(importNo)));
    }

    /**
     * 批次下账单流水分页，recordType 可选 PAY/REFUND 过滤。
     */
    @GetMapping("/imports/{importNo}/records")
    public R<PageVO<BillRecordVO>> listRecords(
        @PathVariable String importNo,
        @RequestParam(value = "recordType", required = false) String recordType,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "10") int size) {
        PageVO<BillRecord> result = billReconcileService.listRecords(importNo, recordType, page, size);
        PageVO<BillRecordVO> vo = new PageVO<>();
        vo.setTotal(result.getTotal());
        vo.setPage(result.getPage());
        vo.setSize(result.getSize());
        vo.setRecords(BillRecordVO.from(result.getRecords()));
        return R.ok(vo);
    }

    /**
     * 批次下对账差异单分页，bizType/discrepancyType/status 可选过滤。
     */
    @GetMapping("/imports/{importNo}/discrepancies")
    public R<PageVO<BillDiscrepancyVO>> listDiscrepancies(
        @PathVariable String importNo,
        @RequestParam(value = "bizType", required = false) String bizType,
        @RequestParam(value = "discrepancyType", required = false) String discrepancyType,
        @RequestParam(value = "status", required = false) String status,
        @RequestParam(defaultValue = "1") int page,
        @RequestParam(defaultValue = "10") int size) {
        PageVO<BillReconcileDiscrepancy> result =
            billReconcileService.listDiscrepancies(importNo, bizType, discrepancyType, status, page, size);
        PageVO<BillDiscrepancyVO> vo = new PageVO<>();
        vo.setTotal(result.getTotal());
        vo.setPage(result.getPage());
        vo.setSize(result.getSize());
        vo.setRecords(BillDiscrepancyVO.from(result.getRecords()));
        return R.ok(vo);
    }

    /**
     * 单条差异数据下钻：渠道原始账 + 平台账本候选记录 + 逐字段核验结果。
     */
    @GetMapping("/discrepancies/{id}/drilldown")
    public R<BillReconcileDrilldownVO> drilldown(@PathVariable Long id) {
        return R.ok(BillReconcileDrilldownVO.from(billReconcileService.getDrilldown(id)));
    }

    /**
     * 人工标记差异单已处理。
     */
    @PostMapping("/discrepancies/{id}/resolve")
    public R<BillDiscrepancyVO> resolveDiscrepancy(
        @PathVariable Long id,
        @RequestBody @Valid ResolveDiscrepancyRequest request) {
        BillReconcileDiscrepancy discrepancy =
            billReconcileService.resolveDiscrepancy(id, request.getResolveRemark());
        return R.ok(BillDiscrepancyVO.from(discrepancy));
    }
}
