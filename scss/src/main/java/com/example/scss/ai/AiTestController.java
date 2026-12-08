package com.example.scss.ai;

import com.example.scss.annotation.RequireRole;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/ai")
public class AiTestController {
    private final ChatClient chatClient;
    public AiTestController(ChatClient.Builder builder ) {
        this.chatClient = builder.build();
    }
    @GetMapping("/test")
    public String test() {
        return chatClient.prompt().user("你好，请用一句话介绍你自己。").call().content();
    }
}
//123456
//ScssRedis2026!