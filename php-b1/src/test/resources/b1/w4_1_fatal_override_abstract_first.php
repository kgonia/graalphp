<?php
interface Job { public function handle(); }
class SendMail implements Job
{
    #[\Override]
    public function queue() {}
}
