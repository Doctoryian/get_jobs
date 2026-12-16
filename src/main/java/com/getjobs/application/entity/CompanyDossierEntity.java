package com.getjobs.application.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 本机企业档案与风控评估持久化实体（按归一化公司名四平台共享）。
 */
@Data
@TableName("gj_company_dossier")
public class CompanyDossierEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("company_key")
    private String companyKey;

    @TableField("company_name")
    private String companyName;

    /** NONE / FAVORITE / WATCH / CAUTION / BLOCKED */
    @TableField("stance")
    private String stance;

    @TableField("user_note")
    private String userNote;

    @TableField("established_date")
    private String establishedDate;

    @TableField("registered_capital")
    private String registeredCapital;

    @TableField("insured_count")
    private String insuredCount;

    @TableField("operating_status")
    private String operatingStatus;

    @TableField("legal_rep")
    private String legalRep;

    @TableField("litigation_summary")
    private String litigationSummary;

    /** MANUAL_PASTE / OFFICIAL_API / MANUAL */
    @TableField("registry_source")
    private String registrySource;

    @TableField("registry_updated_at")
    private String registryUpdatedAt;

    @TableField("ai_review_json")
    private String aiReviewJson;

    @TableField("ai_reviewed_at")
    private String aiReviewedAt;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
