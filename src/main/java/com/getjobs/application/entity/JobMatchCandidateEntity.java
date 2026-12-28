package com.getjobs.application.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 简历与岗位 JD 匹配候选记录（先抓取 AI 打分，支持界面预览与人工勾选投递）。
 */
@Data
@TableName(value = "gj_job_match_candidate", autoResultMap = true)
public class JobMatchCandidateEntity {

    /** 只记录本机观察到的动作和当时用于匹配的材料，不代表平台已收件。 */
    public record DeliveryTrace(String day, String kind, String resumeVersionId, String resumeLabel,
                                String greetingDraft, String jdSummary, String jdSource) {}

    public record Condition(String state, String source, String evidence) {}

    public record Care(int revision, boolean archived, boolean stale, Integer commuteMinutes,
                       Map<String, Boolean> answers, Map<String, Condition> conditions, int matched, int requested,
                       boolean excluded, boolean canExclude) {}

    @TableField(exist = false)
    private Care care;

    @JsonIgnore
    @TableField(exist = false)
    private boolean archivedForDelivery;

    /** 列表查询时检查所有轮次，不把本轮未操作误当成从未操作。 */
    @JsonIgnore
    @TableField(exist = false)
    private boolean recordedAction;

    /** 只对主动核对材料的本地请求生成，不入库；图片仅返回文件名及大小。 */
    public record DeliveryReview(String revision, String message, String repeatMessage, String imageName,
                                 long imageSize, @JsonIgnore String imageDigest, String blockedReason) {}

    @TableField(exist = false)
    private DeliveryReview deliveryReview;

    /** 当前防重记录与材料的单岗核对标识，不是投递许可。 */
    @TableField(exist = false)
    private String retryReview;

    /** 仅从本人明确提交、且已校验的单岗确认单传到建批锁内，不从列表推断同意。 */
    @JsonIgnore
    @TableField(exist = false)
    private String confirmedRetry;

    /** 只由受理时写入内存，防止普通抓岗误推进本人的定向清单。 */
    @JsonIgnore
    @TableField(exist = false)
    private String selectedBatchId;

    /** 仅在读取时关联本机岗位观察，不再存一份 HR 资料或改变原始评分。 */
    public record BossFacts(String activity, String observedAt, String status, boolean closed,
                            String blacklistReason, String outsourcingReason) {
        public boolean blocked() {
            return closed || blacklistReason != null || outsourcingReason != null;
        }
    }

    @TableField(exist = false)
    private BossFacts bossFacts;

    /** 与评分、开场白编辑和平台回执分别留痕。首次收录时间使用候选行的 createdAt。 */
    public record RadarFact(long candidateId, long roundId, String kind, String observedAt, String lastOpenAt,
                            String previousSalary, String previousJd, String recordedSalary, String recordedJd,
                            Long repostOf, boolean actionPending) {}

    @TableField(exist = false)
    private RadarFact radar;

    /** 0-Token 站内企业画像与风控摘要，列表渲染时本地附带，不产生外网请求。 */
    public record CompanyBrief(String industry, String scale, String financingStage,
                               String riskLevel, int riskScore, String stance,
                               String insuredCount, int postingCount, int repostCount,
                               String topAlert, boolean aiReviewed) {}

    @TableField(exist = false)
    private CompanyBrief companyBrief;

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("platform")
    private String platform;

    @TableField("keyword")
    private String keyword;

    @TableField("company_name")
    private String companyName;

    @TableField("job_name")
    private String jobName;

    @TableField("salary")
    private String salary;

    @TableField("location")
    private String location;

    @TableField("job_url")
    private String jobUrl;

    @TableField("encrypt_id")
    private String encryptId;

    @JsonIgnore
    @TableField("posting_key")
    private String postingKey;

    @TableField("jd_source")
    private String jdSource;

    @TableField("jd_summary")
    private String jdSummary;

    @TableField("score")
    private Integer score;

    @TableField("decision")
    private String decision;

    @TableField("matched_evidence")
    private String matchedEvidence;

    @TableField("risk_reason")
    private String riskReason;

    // 插入后仅由手动保存或完整诊断更新，重扫不能覆盖已保存或主动清空的草稿。
    @TableField(value = "greeting_draft", updateStrategy = FieldStrategy.NEVER)
    private String greetingDraft;

    @TableField("resume_version_id")
    private String resumeVersionId;

    @TableField("resume_label")
    private String resumeLabel;

    @TableField(value = "missing_skills", updateStrategy = FieldStrategy.NEVER)
    private String missingSkills;

    @TableField(value = "interview_tips", updateStrategy = FieldStrategy.NEVER)
    private String interviewTips;

    @TableField("benefit_tags")
    private String benefitTags;

    @TableField("red_flag_tags")
    private String redFlagTags;

    // 动作与快照只能通过同一条条件更新写入，重评分和编辑草稿不能回退或覆盖。
    @TableField(value = "delivered", updateStrategy = FieldStrategy.NEVER)
    private Integer delivered;

    @TableField(value = "delivery_trace", typeHandler = JacksonTypeHandler.class, updateStrategy = FieldStrategy.NEVER)
    private DeliveryTrace deliveryTrace;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
