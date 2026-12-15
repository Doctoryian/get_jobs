package com.getjobs.application.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * boss_data 表实体
 */
@Data
@TableName("boss_data")
public class BossJobDataEntity {
    // 只认平台的明确状态，不从 JD 文案、登录过期或缺少沟通按钮推断已关闭。
    public static final java.util.List<String> CLOSED_LABELS = java.util.List.of(
            "已关闭", "职位已关闭", "该职位已关闭", "岗位已关闭", "该岗位已关闭", "职位已下线",
            "该职位已下线", "已下线", "职位已失效", "该职位已失效", "招聘已结束", "停止招聘", "已停止招聘");

    public static boolean isClosedStatus(String status) {
        return status != null && CLOSED_LABELS.contains(status.strip());
    }

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField("encrypt_id")
    private String encryptId;

    @TableField("encrypt_user_id")
    private String encryptUserId;

    @TableField("company_name")
    private String companyName;

    @TableField("job_name")
    private String jobName;

    @TableField("salary")
    private String salary;

    @TableField("location")
    private String location;

    @TableField("experience")
    private String experience;

    @TableField("degree")
    private String degree;

    @TableField("hr_name")
    private String hrName;

    @TableField("hr_position")
    private String hrPosition;

    @TableField("hr_active_status")
    private String hrActiveStatus;

    @TableField("delivery_status")
    private String deliveryStatus; // 默认 未投递 / 已投递 / 已过滤 / 投递失败

    @TableField("job_description")
    private String jobDescription;

    @TableField("job_url")
    private String jobUrl;

    @TableField("recruitment_status")
    private String recruitmentStatus;

    @TableField("company_address")
    private String companyAddress;

    @TableField("industry")
    private String industry;

    @TableField("introduce")
    private String introduce;

    @TableField("financing_stage")
    private String financingStage;

    @TableField("company_scale")
    private String companyScale;

    @TableField("created_at")
    private LocalDateTime createdAt;

    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
