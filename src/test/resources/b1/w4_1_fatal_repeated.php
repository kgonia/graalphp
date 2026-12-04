<?php
#[Route('/a')] #[Route('/b')]
class Controller
{
    public function f(
        #[\SensitiveParameter]
        #[\SensitiveParameter]
        $q,
    ) {}
}
