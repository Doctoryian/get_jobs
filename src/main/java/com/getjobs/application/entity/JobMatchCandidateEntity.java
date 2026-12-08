package com.getjobs.application.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 简历与岗位 JD 匹配候选记录（先抓取 AI 打分，支持界面预览与人工勾选投递）。
 */
@Data
@TableName("gj_job_match_candidate")
public class JobMatchCandidateEntity {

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

    @TableField("greeting_draft")
    private String greetingDraft;

    @TableField("resume_version_id")
    private String resumeVersionId;

    @TableField("resume_label")
    private String resumeLabel;

    @TableField("missing_skills")
    private String missingSkills;

    @TableField("interview_tips")
    private String interviewTips;

    @TableField("benefit_tags")
    private String benefitTags;

    @TableField("red_flag_tags")
    private String redFlagTags;

    @TableField("delivered")
    private Integer delivered;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
