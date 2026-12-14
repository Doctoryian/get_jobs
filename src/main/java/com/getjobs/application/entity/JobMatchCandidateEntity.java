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

/**
 * 简历与岗位 JD 匹配候选记录（先抓取 AI 打分，支持界面预览与人工勾选投递）。
 */
@Data
@TableName(value = "gj_job_match_candidate", autoResultMap = true)
public class JobMatchCandidateEntity {

    /** 只记录本机观察到的动作和当时用于匹配的材料，不代表平台已收件。 */
    public record DeliveryTrace(String day, String kind, String resumeVersionId, String resumeLabel,
                                String greetingDraft, String jdSummary, String jdSource) {}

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
